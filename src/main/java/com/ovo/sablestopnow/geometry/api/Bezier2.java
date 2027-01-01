package com.ovo.sablestopnow.geometry.api;

/** 三次贝塞尔曲线：{@code p0 -> c1 -> c2 -> p3}。 */
public record Bezier2(Vec2 p0, Vec2 c1, Vec2 c2, Vec2 p3) implements Curve2D {
}
