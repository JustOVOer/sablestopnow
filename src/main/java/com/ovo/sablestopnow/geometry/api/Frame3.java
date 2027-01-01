package com.ovo.sablestopnow.geometry.api;

/**
 * 草图坐标系：原点 + 右手正交轴 {@code n = u × v}。
 * 草图平面坐标 {@code (u,v)} → 模型坐标 {@code origin + u*U + v*V}。
 */
public record Frame3(Vec3 origin, Vec3 u, Vec3 v, Vec3 n) {
}
