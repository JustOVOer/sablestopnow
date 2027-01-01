package com.ovo.sablestopnow.geometry.api;

/** 直线段：从 {@code a} 到 {@code b}。 */
public record Line2(Vec2 a, Vec2 b) implements Curve2D {
}
