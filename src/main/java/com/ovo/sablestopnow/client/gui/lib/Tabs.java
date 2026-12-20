package com.ovo.sablestopnow.client.gui.lib;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 标签栏（SW 式功能分组）：选中块会从当前位置滑到新位置。
 *
 * <p>选中项是 {@link #model}（一份 {@link Prop}），不是控件字段 —— 切页后重建控件时
 * 不会回到第一页，别的模块也能读「现在是哪一页」而不用去问控件。
 */
public class Tabs extends Widget {

    public static class Tab {
        public final String id;
        public Component label;
        @Nullable
        public ResourceLocation icon;
        /** 横向 3D 动图 sprite sheet（未选中 tab / 悬停播放)。 */
        @Nullable
        public ResourceLocation iconSheet;
        /** 当前 tab（米白底）使用的深色线稿 sheet；为空时退回 iconSheet。 */
        @Nullable
        public ResourceLocation iconSheetActive;
        public int sheetFrameW = 36;
        public int sheetFrameH = 36;
        public int sheetFrameCount = 24;
        public double iconFps = 10.0;
        /** 绘制尺寸（逻辑像素）。36px 帧按 GUI scale=2 画成 18 逻辑像素 = 36 屏幕像素，1px 线条即 1 屏幕像素。 */
        public int iconSize = 18;
        private double iconClock;
        private boolean iconHovered;
        public boolean enabled = true;
        /** 窄屏时的短标签（见 {@link Layouts#hboxFit(int, int)}、{@link #setCompact(boolean)}）。 */
        @Nullable
        public Component compactLabel;
        /** 悬停提示。 */
        @Nullable
        public Component tooltip;

        public Tab(final String id, final Component label) {
            this.id = id;
            this.label = label;
        }

        public Tab(final String id, final String labelKey) {
            this(id, Component.translatable(labelKey));
        }

        public Tab icon(@Nullable final ResourceLocation texture) {
            this.icon = texture;
            return this;
        }

        /** 3D 动图 sheet（inactive）及对应深色 active 版本。 */
        public Tab iconSheet(@Nullable final ResourceLocation inactive,
                             @Nullable final ResourceLocation active,
                             final int frameSize, final int frames, final double fps,
                             final int drawSize) {
            this.iconSheet = inactive;
            this.iconSheetActive = active;
            this.sheetFrameW = Math.max(1, frameSize);
            this.sheetFrameH = Math.max(1, frameSize);
            this.sheetFrameCount = Math.max(0, frames);
            if (fps > 0.0) {
                this.iconFps = fps;
            }
            this.iconSize = Math.max(1, drawSize);
            return this;
        }

        public Tab compact(@Nullable final Component value) {
            this.compactLabel = value;
            return this;
        }

        public Tab compact(final String translationKey) {
            return compact(Component.translatable(translationKey));
        }

        public Tab tooltip(final String translationKey) {
            this.tooltip = Component.translatable(translationKey);
            return this;
        }
    }

    public final List<Tab> tabs = new ArrayList<>();
    /** 唯一真相：当前选中的标签 id。 */
    public Prop<String> model;
    /** 切页通知（不是改值）。 */
    @Nullable
    public Consumer<String> onChange;
    public int tabGap = 1;
    public int padX = 7;
    /** 当前是否处于紧凑模式（由 {@link Layouts#hboxFit(int, int)} 设置）。 */
    public boolean compact;

    /** 标签栏自己排版，所以「压窄」必须真的换短标签，否则内部仍按长标签铺、照样溢出。 */
    @Override
    public void setCompact(final boolean value) {
        this.compact = value;
    }

    public final Anim indicatorX = Anim.of(0.0).speed(18.0);
    public final Anim indicatorW = Anim.of(0.0).speed(18.0);
    public final Anim hoverX = Anim.of(0.0).speed(24.0);
    public final Anim hoverW = Anim.of(0.0).speed(24.0);
    private boolean indicatorInit;
    private int hoverIndex = -1;

    public Tabs(final Prop<String> model) {
        this.model = model;
        this.prefH = 15;
        this.prefW = AUTO;
        Cmd.declare(model.key());
    }

    public Tabs add(final Tab tab) {
        tabs.add(tab);
        return this;
    }

    /** 外部设置选中项。 */
    public Tabs select(final String id) {
        if (model != null) {
            Cmd.run(model.key(), () -> model.set(id));
        }
        return this;
    }

    public String selected() {
        return model == null ? null : model.get();
    }

    @Override
    public void measure(final UiContext ctx) {
        int total = 0;
        for (final Tab tab : tabs) {
            total += tabW(ctx, tab) + tabGap;
        }
        w = Math.max(minW, total);
        h = Math.max(minH, prefH >= 0 ? prefH : 15);
    }

    private int tabW(final UiContext ctx, final Tab tab) {
        final int iconW = iconWidth(tab);
        return ctx.textW(labelOf(tab)) + padX * 2 + (iconW > 0 ? iconW + 3 : 0);
    }

    private static int iconWidth(final Tab tab) {
        if (tab.iconSheet != null && tab.sheetFrameCount > 0) {
            return Math.max(1, tab.iconSize);
        }
        return tab.icon != null ? 8 : 0;
    }

    /** 与 Button 一致的乒乓循环：sheet 只存正放帧，播放到底再倒放。 */
    private static int iconFrameIndex(final Tab tab) {
        final int count = tab.sheetFrameCount;
        if (count <= 1) {
            return 0;
        }
        final int total = count * 2 - 2;
        final int step = (int) Math.floor(Math.max(0.0, tab.iconClock) * tab.iconFps) % total;
        return step < count ? step : total - step;
    }

    private String labelOf(final Tab tab) {
        if (compact && tab.compactLabel != null) {
            return tab.compactLabel.getString();
        }
        return tab.label.getString();
    }

    @Override
    public void update(final UiContext ctx, final double dt) {
        int cursor = x;
        int hoverAt = -1;
        int hoverPos = 0;
        int hoverWidth = 0;
        for (int i = 0; i < tabs.size(); i++) {
            final Tab tab = tabs.get(i);
            final int tw = tabW(ctx, tab);
            if (tab.id.equals(selected())) {
                if (!indicatorInit) {
                    indicatorX.snap(cursor);
                    indicatorW.snap(tw);
                    indicatorInit = true;
                } else {
                    indicatorX.to(cursor);
                    indicatorW.to(tw);
                }
            }
            final boolean overTab = ctx.isHovered(this) && ctx.mouseX >= cursor
                    && ctx.mouseX < cursor + tw;
            if (overTab && tab.enabled) {
                tab.iconHovered = true;
                if (ctx.animations && tab.iconSheet != null) {
                    tab.iconClock += Math.max(0.0, dt);
                }
            } else {
                tab.iconHovered = false;
                tab.iconClock = 0.0;
            }
            if (overTab && tab.enabled && !tab.id.equals(selected())) {
                hoverAt = i;
                hoverPos = cursor;
                hoverWidth = tw;
            }
            cursor += tw + tabGap;
        }
        if (hoverAt >= 0) {
            if (hoverIndex < 0) {
                hoverX.snap(hoverPos);
                hoverW.snap(hoverWidth);
            } else {
                hoverX.to(hoverPos);
                hoverW.to(hoverWidth);
            }
        }
        hoverIndex = hoverAt;
        indicatorX.tick(ctx.animations, dt);
        indicatorW.tick(ctx.animations, dt);
        hoverX.tick(ctx.animations, dt);
        hoverW.tick(ctx.animations, dt);
    }

    @Override
    public boolean mouseDown(final UiContext ctx, final double mx, final double my, final int button) {
        int cursor = x;
        for (final Tab tab : tabs) {
            final int tw = tabW(ctx, tab);
            if (mx >= cursor && mx < cursor + tw) {
                if (tab.enabled && !tab.id.equals(selected())) {
                    Cmd.run(model == null ? "tabs.select" : model.key(), () -> {
                        if (model != null) {
                            model.set(tab.id);
                        }
                    });
                    if (onChange != null) {
                        onChange.accept(tab.id);
                    }
                }
                return true;
            }
            cursor += tw + tabGap;
        }
        return true;
    }

    @Override
    public void render(final UiContext ctx, final GuiGraphics g) {
        final UiTheme th = ctx.theme;
        UiDraw.panelTexture(g, UiTextures.PANEL_DARK, x, y, w, h, 0xFFFFFFFF);

        if (hoverIndex >= 0 && hoverW.value() > 0.5) {
            final int hx = (int) Math.round(hoverX.value());
            final int hw = Math.max(1, (int) Math.round(hoverW.value()));
            UiDraw.buttonTexture(g, UiTextures.BUTTON_HOVER, hx, y, hw, Math.max(1, h - 2),
                    0x44FFFFFF);
        }

        int cursor = x;
        for (final Tab tab : tabs) {
            final int tw = tabW(ctx, tab);
            final boolean active = tab.id.equals(selected());
            final int bodyY = y;
            final int bodyH = Math.max(1, h - 2);

            UiDraw.nineSlice(g, active ? UiTextures.TAB_ACTIVE : UiTextures.TAB_INACTIVE,
                    cursor, bodyY, tw, bodyH,
                    UiTextures.TAB_W, UiTextures.TAB_H, UiTextures.TAB_BORDER, 0xFFFFFFFF);
            if (active) {
                // 向上突出的 45° 三角：单独画在 tab 上沿之外，不占文字宽度、不拉伸。
                UiDraw.image(g, UiTextures.TAB_ARROW_UP,
                        cursor + (tw - 11) / 2, y - 4, 11, 6, 11, 6, 0xFFFFFFFF);
            }

            int tx = cursor + padX;
            final int iconW = iconWidth(tab);
            if (tab.iconSheet != null && tab.sheetFrameCount > 0) {
                final ResourceLocation sheet = active && tab.iconSheetActive != null
                        ? tab.iconSheetActive : tab.iconSheet;
                final int idx = tab.iconHovered && ctx.animations
                        ? iconFrameIndex(tab) : tab.sheetFrameCount - 1;
                UiDraw.crisp(sheet);
                UiDraw.iconFrame(g, sheet, tx, bodyY + (bodyH - iconW) / 2, iconW,
                        (float) (idx * tab.sheetFrameW), 0.0f,
                        tab.sheetFrameW, tab.sheetFrameH,
                        tab.sheetFrameW * tab.sheetFrameCount, tab.sheetFrameH,
                        0xFFFFFFFF);
                tx += iconW + 3;
            } else if (tab.icon != null) {
                UiDraw.icon(g, tab.icon, tx, bodyY + (bodyH - 8) / 2, 8, 0xFFFFFFFF);
                tx += 11;
            }
            UiDraw.text(g, ctx.font, labelOf(tab), tx,
                    textY(ctx, y, Math.max(1, h - 2)),
                    active ? th.textOnIvory : (tab.enabled ? th.textDim : th.textDisabled),
                    th.fontScale, false);
            cursor += tw + tabGap;
        }
    }
}
