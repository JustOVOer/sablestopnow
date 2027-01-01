package com.ovo.sablestopnow.geometry.api;

/**
 * 圆弧：圆心、半径、起始角与**带符号**扫角（弧度）。
 * 正向（逆时针）扫角为正；反向遍历一条草图边时扫角取负、起始角移到原终点。
 */
public record Arc2(Vec2 center, double radius, double startAngleRad, double sweepAngleRad)
        implements Curve2D {
}
