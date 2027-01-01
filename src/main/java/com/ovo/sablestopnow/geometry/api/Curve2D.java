package com.ovo.sablestopnow.geometry.api;

/**
 * 精确二维轮廓曲线。轮廓不再只传采样折线：线段、圆弧、整圆、三次贝塞尔都保留
 * 解析类型，供 smlibpy 等 B-rep 内核直接构造精确边。
 *
 * <p>{@code NurbCurve2} 为将来的自由曲线预留，当前草图的四类图元已全部覆盖。
 */
public sealed interface Curve2D permits Line2, Arc2, Circle2, Bezier2 {
}
