package com.ovo.sablestopnow.geometry.api;

import java.util.ArrayList;
import java.util.List;

/**
 * 一个精确二维区域：一条外环 + 若干内环（孔）。
 *
 * <p>外环/孔的角色由本结构明确给出；内核不能自行把孔当外环。
 */
public record Region2D(List<Curve2D> outer, List<List<Curve2D>> holes) {

    public Region2D {
        outer = List.copyOf(outer);
        final List<List<Curve2D>> copy = new ArrayList<>(holes.size());
        for (final List<Curve2D> hole : holes) {
            copy.add(List.copyOf(hole));
        }
        holes = List.copyOf(copy);
    }

    /** 该区域是否没有任何曲线（空区域）。 */
    public boolean isEmpty() {
        return outer.isEmpty();
    }

    /** 是否没有任何孔。 */
    public boolean hasHoles() {
        return !holes.isEmpty();
    }
}
