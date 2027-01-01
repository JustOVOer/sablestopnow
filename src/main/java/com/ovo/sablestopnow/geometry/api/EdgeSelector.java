package com.ovo.sablestopnow.geometry.api;

import java.util.List;

/**
 * 圆角棱选择器：用几何锚点（端点、折线、相邻面法线）匹配 B-rep 棱/相切链，
 * 不依赖会话拓扑 ID。
 */
public record EdgeSelector(Vec3 a, Vec3 b, List<Vec3> polyline,
                           Vec3 faceNormal1, Vec3 faceNormal2, Role role) {

    public enum Role {
        ONE_EDGE,
        TANGENT_CHAIN
    }

    public EdgeSelector {
        polyline = List.copyOf(polyline);
    }
}
