package com.ovo.sablestopnow.geometry.api;

import java.util.List;

/**
 * 精确二维草图轮廓：若干区域，每个区域由解析曲线组成。
 *
 * <p>这是前端交给几何内核的输入类型；与旧的采样 {@code SketchProfiles.Profile}
 * 并存，旧路径（采样多边形 + CSG/Manifold）行为不变。
 */
public record Profile2D(List<Region2D> regions) {

    public Profile2D {
        regions = List.copyOf(regions);
    }

    public static Profile2D empty() {
        return new Profile2D(List.of());
    }

    public boolean isEmpty() {
        return regions.isEmpty();
    }
}
