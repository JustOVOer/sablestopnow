package com.ovo.sablestopnow.geometry.api;

import org.jetbrains.annotations.Nullable;

/** 精确测量；物理质量必须使用 {@code volume}，不能用网格体积替代。 */
public record MeasureInfo(double volume, double area, BBox bbox,
                          @Nullable Vec3 center, @Nullable MassProperties massProperties,
                          int solidCount) {

    public record BBox(Vec3 min, Vec3 max) {
    }

    public record MassProperties(double mass, Vec3 center, double[][] inertia) {

        public MassProperties {
            final double[][] copy = new double[inertia.length][];
            for (int i = 0; i < inertia.length; i++) {
                copy[i] = inertia[i].clone();
            }
            inertia = copy;
        }
    }
}
