package com.ovo.sablestopnow.geometry.api;

import org.jetbrains.annotations.Nullable;

/**
 * 一次 {@code bake} 请求：拓扑、逐面网格与精确测量应尽量一次返回，
 * 避免每帧多次往返。
 */
public record BakeSpec(@Nullable TessellationSpec tessellation, boolean topology,
                       boolean measures, @Nullable WireframeSpec wireframe) {

    public static BakeSpec render() {
        return new BakeSpec(TessellationSpec.render(), true, true, null);
    }

    public static BakeSpec topologyOnly() {
        return new BakeSpec(null, true, false, null);
    }
}
