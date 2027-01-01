package com.ovo.sablestopnow.geometry.api;

import org.jetbrains.annotations.Nullable;

/**
 * 一次 bake 的结果：成功时给出所求输出，失败时只给出结构化错误，
 * 不携带部分无效几何。
 */
public record BakeResult(@Nullable TopologyInfo topology, @Nullable TessellatedMesh mesh,
                         @Nullable MeasureInfo measures, @Nullable GeometryError error) {

    public boolean ok() {
        return error == null;
    }

    public static BakeResult failed(final GeometryError error) {
        return new BakeResult(null, null, null, error);
    }

    public static BakeResult success(@Nullable final TopologyInfo topology,
                                     @Nullable final TessellatedMesh mesh,
                                     @Nullable final MeasureInfo measures) {
        return new BakeResult(topology, mesh, measures, null);
    }
}
