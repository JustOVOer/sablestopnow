package com.ovo.sablestopnow.client.gui.lib;

import net.minecraft.client.gui.GuiGraphics;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * 贝塞尔曲线编辑器（两个可拖手柄）。
 *
 * <p>曲线永远是 `(0,0) → (1,1)`，手柄 `P1=(x1,y1)`、`P2=(x2,y2)`。
 * `x` 夹在 0–1（横向单调），`y` 允许超出 0–1（设计文档要求曲线可以 >1 或 <0）。
 * 显示范围 y∈[-1,2]，超出部分只是画不下，值不被裁掉。
 */
public final class BezierEditor extends Widget {

    private static final double Y_MIN = -1.0;
    private static final double Y_MAX = 2.0;

    public final Prop<Double> x1;
    public final Prop<Double> y1;
    public final Prop<Double> x2;
    public final Prop<Double> y2;
    /** 拖动/松手后通知（写回业务静态字段用）。 */
    @Nullable
    public Runnable onChanged;

    private int dragging = -1;

    public BezierEditor(final Prop<Double> x1, final Prop<Double> y1,
                        final Prop<Double> x2, final Prop<Double> y2) {
        this.x1 = x1;
        this.y1 = y1;
        this.x2 = x2;
        this.y2 = y2;
        this.prefW = Widget.FILL;
        this.prefH = 92;
    }

    @Override
    public void render(final UiContext ctx, final GuiGraphics g) {
        final UiTheme t = theme(ctx);
        UiDraw.rect(g, x, y, w, h, t.panelDark);
        UiDraw.rectOutline(g, x, y, w, h, t.borderSoft, 1);
        final int pad = 5;
        final int labelH = 10;
        final int pw = Math.max(10, w - pad * 2);
        final int ph = Math.max(10, h - pad * 2 - labelH);
        final int ox = x + pad;
        final int oy = y + pad;

        // 网格：横向 0/0.25/0.5/0.75/1，纵向 0/0.5/1
        for (int i = 0; i <= 4; i++) {
            final int gx = ox + Math.round(pw * i / 4.0f);
            UiDraw.line(g, gx, oy, gx, oy + ph, 0x224A5A8A);
        }
        for (int i = 0; i <= 4; i++) {
            final double v = -0.5 + i * 0.5;
            if (v < Y_MIN || v > Y_MAX) {
                continue;
            }
            final int gy = sy(oy, ph, v);
            UiDraw.line(g, ox, gy, ox + pw, gy, 0x224A5A8A);
        }

        final double cx1 = clamp01(this.x1.get());
        final double cy1 = this.y1.get();
        final double cx2 = clamp01(this.x2.get());
        final double cy2 = this.y2.get();

        // 手柄臂
        UiDraw.line(g, sx(ox, pw, 0), sy(oy, ph, 0), sx(ox, pw, cx1), sy(oy, ph, cy1),
                0x66FFCC55);
        UiDraw.line(g, sx(ox, pw, 1), sy(oy, ph, 1), sx(ox, pw, cx2), sy(oy, ph, cy2),
                0x66FFCC55);

        // 曲线：直接按参数 s 采样（X(s), Y(s)）
        int px = 0;
        int py = 0;
        for (int i = 0; i <= 64; i++) {
            final double s = i / 64.0;
            final int gx = sx(ox, pw, bezier(s, cx1, cx2));
            final int gy = sy(oy, ph, bezier(s, cy1, cy2));
            if (i > 0) {
                UiDraw.line(g, px, py, gx, gy, 0xFF7FD4FF);
            }
            px = gx;
            py = gy;
        }

        // 手柄方块
        drawHandle(g, sx(ox, pw, cx1), sy(oy, ph, cy1), 0xFFFFCC55);
        drawHandle(g, sx(ox, pw, cx2), sy(oy, ph, cy2), 0xFFFFCC55);

        // 数值
        final String label = String.format(Locale.ROOT,
                "(%.2f,%.2f) (%.2f,%.2f)", cx1, cy1, cx2, cy2);
        UiDraw.text(g, ctx.font, label, ox, y + h - labelH, t.textDim, 1.0f, false);
    }

    private static void drawHandle(final GuiGraphics g, final int hx, final int hy, final int argb) {
        UiDraw.rect(g, hx - 2, hy - 2, 5, 5, argb);
        UiDraw.rectOutline(g, hx - 2, hy - 2, 5, 5, 0xFF101430, 1);
    }

    private static double bezier(final double s, final double p1, final double p2) {
        final double inv = 1.0 - s;
        return 3.0 * inv * inv * s * p1 + 3.0 * inv * s * s * p2 + s * s * s;
    }

    private int sx(final int ox, final int pw, final double u) {
        return ox + (int) Math.round(pw * clamp01(u));
    }

    private int sy(final int oy, final int ph, final double v) {
        final double clamped = Math.max(Y_MIN, Math.min(Y_MAX, v));
        final double f = (clamped - Y_MIN) / (Y_MAX - Y_MIN);
        return oy + ph - (int) Math.round(ph * f);
    }

    private double ux(final int ox, final int pw, final double mouseX) {
        return clamp01((mouseX - ox) / (double) Math.max(1, pw));
    }

    private double vy(final int oy, final int ph, final double mouseY) {
        final double f = (oy + ph - mouseY) / (double) Math.max(1, ph);
        return Math.max(Y_MIN, Math.min(Y_MAX, Y_MIN + f * (Y_MAX - Y_MIN)));
    }

    private int[] plotBox() {
        final int pad = 5;
        final int labelH = 10;
        return new int[] {x + pad, y + pad, Math.max(10, w - pad * 2),
                Math.max(10, h - pad * 2 - labelH)};
    }

    @Override
    public boolean mouseDown(final UiContext ctx, final double mx, final double my, final int button) {
        if (button != 0 || !hit(mx, my)) {
            return false;
        }
        final int[] box = plotBox();
        final int cx1 = sx(box[0], box[2], clamp01(x1.get()));
        final int cy1 = sy(box[1], box[3], y1.get());
        final int cx2 = sx(box[0], box[2], clamp01(x2.get()));
        final int cy2 = sy(box[1], box[3], y2.get());
        final double d1 = (mx - cx1) * (mx - cx1) + (my - cy1) * (my - cy1);
        final double d2 = (mx - cx2) * (mx - cx2) + (my - cy2) * (my - cy2);
        this.dragging = d1 <= d2 ? 1 : 2;
        if (Math.min(d1, d2) > 144.0) {
            // 点空白：把最近的手柄挪过来
            if (this.dragging == 1) {
                this.x1.set(ux(box[0], box[2], mx));
                this.y1.set(vy(box[1], box[3], my));
            } else {
                this.x2.set(ux(box[0], box[2], mx));
                this.y2.set(vy(box[1], box[3], my));
            }
        }
        changed();
        return true;
    }

    @Override
    public void mouseDrag(final UiContext ctx, final double mx, final double my, final int button,
                          final double dx, final double dy) {
        if (this.dragging < 1) {
            return;
        }
        final int[] box = plotBox();
        final double u = ux(box[0], box[2], mx);
        final double v = vy(box[1], box[3], my);
        if (this.dragging == 1) {
            this.x1.set(u);
            this.y1.set(v);
        } else {
            this.x2.set(u);
            this.y2.set(v);
        }
        changed();
    }

    @Override
    public void mouseUp(final UiContext ctx, final double mx, final double my, final int button) {
        if (this.dragging >= 1) {
            this.dragging = -1;
            changed();
        }
    }

    private void changed() {
        final Runnable hook = this.onChanged;
        if (hook != null) {
            hook.run();
        }
    }

    private static double clamp01(final double v) {
        return v < 0.0 ? 0.0 : Math.min(v, 1.0);
    }
}
