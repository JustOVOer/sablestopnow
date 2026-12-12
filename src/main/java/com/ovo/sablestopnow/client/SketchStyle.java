package com.ovo.sablestopnow.client;

import com.ovo.sablestopnow.SablestopNowConfig;

/**
 * 草图“屏幕固定尺寸”的唯一换算出口。
 *
 * <h2>为什么需要它</h2>
 * 草图的几何本身必须活在世界空间里（{@code SketchRenderer} 用世界四边形画线），
 * 但线宽、点框、尺寸箭头、虚线节距、文字高度这些**装饰尺寸**不应该跟着镜头缩放。
 * 做法是每帧从相机取 {@code worldPerPixel}，把 GUI 像素换算成**当帧的世界格**，
 * 再交给世界空间渲染器。几何长度仍然只由变量值决定。
 *
 * <p>⚠ 这里只做 px → world 的换算，**不画任何东西**；HUD 不参与草图几何线条。
 *
 * <p>配置项在 {@code SablestopNowConfig} 的 {@code sketch} 段；每帧缓存一次，
 * 避免在逐图元的循环里反复读配置。
 */
public final class SketchStyle {

    /** 相机目标深度处 1 GUI 像素对应的世界格数；由渲染器每帧注入。 */
    private static double worldPerPixel = 0.01;

    private static double lineWidthPx = 1.5;
    private static double dimensionLineWidthPx = 1.0;
    private static double gridLineWidthPx = 1.0;
    private static double pointSizePx = 8.0;
    private static double dimensionArrowPx = 8.0;
    private static double dimensionOffsetPx = 24.0;
    private static double pickRadiusPx = 6.0;
    private static double pointPickRadiusPx = 8.0;
    private static double textHeightPx = 9.0;
    private static double dashOnPx = 7.0;
    private static double dashOffPx = 5.0;
    private static double inferenceLengthPx = 200.0;
    private static double originAxisPx = 28.0;

    private SketchStyle() {
    }

    /** 每帧开头调用（`SketchRenderer.onRenderLevel`）。 */
    public static void beginFrame(final double value) {
        worldPerPixel = (Double.isFinite(value) && value > 1.0e-9) ? value : 0.01;
        lineWidthPx = positive(SablestopNowConfig.sketchLineWidthPx(), 1.5);
        dimensionLineWidthPx = positive(SablestopNowConfig.sketchDimensionLineWidthPx(), 1.0);
        gridLineWidthPx = positive(SablestopNowConfig.sketchGridLineWidthPx(), 1.0);
        pointSizePx = positive(SablestopNowConfig.sketchPointSizePx(), 8.0);
        dimensionArrowPx = positive(SablestopNowConfig.sketchDimensionArrowPx(), 8.0);
        dimensionOffsetPx = positive(SablestopNowConfig.sketchDimensionOffsetPx(), 24.0);
        pickRadiusPx = positive(SablestopNowConfig.sketchPickRadiusPx(), 6.0);
        pointPickRadiusPx = positive(SablestopNowConfig.sketchPointPickRadiusPx(), 8.0);
        textHeightPx = positive(SablestopNowConfig.sketchTextHeightPx(), 9.0);
        dashOnPx = positive(SablestopNowConfig.sketchDashOnPx(), 7.0);
        dashOffPx = positive(SablestopNowConfig.sketchDashOffPx(), 5.0);
        inferenceLengthPx = positive(SablestopNowConfig.sketchInferenceLengthPx(), 200.0);
        originAxisPx = positive(SablestopNowConfig.sketchOriginAxisPx(), 28.0);
    }

    private static double positive(final double value, final double fallback) {
        return (Double.isFinite(value) && value > 0.0) ? value : fallback;
    }

    public static double worldPerPixel() {
        return worldPerPixel;
    }

    public static double pxToWorld(final double px) {
        return px * worldPerPixel;
    }

    /** 草图线**全宽**（世界格）；{@code quadLine} 要的是半宽。 */
    public static double lineWidthWorld() {
        return pxToWorld(lineWidthPx);
    }

    public static double lineHalfWorld() {
        return lineWidthWorld() * 0.5;
    }

    /** 尺寸线/界线专用半宽：比草图图元线略细。 */
    public static double dimensionLineHalfWorld() {
        return pxToWorld(dimensionLineWidthPx) * 0.5;
    }

    public static double gridLineHalfWorld() {
        return pxToWorld(gridLineWidthPx) * 0.5;
    }

    /** 点框/点十字的**总**尺寸（世界格）。 */
    public static double pointSizeWorld() {
        return pxToWorld(pointSizePx);
    }

    public static double pointHalfWorld() {
        return pointSizeWorld() * 0.5;
    }

    public static double dimensionArrowWorld() {
        return pxToWorld(dimensionArrowPx);
    }

    public static double dimensionOffsetWorld() {
        return pxToWorld(dimensionOffsetPx);
    }

    public static double dimensionGapWorld() {
        return pxToWorld(3.0);
    }

    public static double dimensionOverWorld() {
        return pxToWorld(6.0);
    }

    public static double pickRadiusWorld() {
        return pxToWorld(pickRadiusPx);
    }

    public static double pointPickRadiusWorld() {
        return pxToWorld(pointPickRadiusPx);
    }

    /** 当前配置的线拾取半径（像素）；hover 计算容差时用。 */
    public static double pickRadiusPx() {
        return pickRadiusPx;
    }

    /** 当前配置的点拾取半径（像素）。 */
    public static double pointPickRadiusPx() {
        return pointPickRadiusPx;
    }

    public static double textHeightWorld() {
        return pxToWorld(textHeightPx);
    }

    public static double dashOnWorld() {
        return pxToWorld(dashOnPx);
    }

    public static double dashOffWorld() {
        return pxToWorld(dashOffPx);
    }

    public static double dashPeriodWorld() {
        return dashOnWorld() + dashOffWorld();
    }

    public static double inferenceLengthWorld() {
        return pxToWorld(inferenceLengthPx);
    }

    public static double originAxisWorld() {
        return pxToWorld(originAxisPx);
    }
}
