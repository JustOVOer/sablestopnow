package com.ovo.sablestopnow.client.gui.lib;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 垂直菜单列表：下拉菜单、补全列表、右键菜单都用它。
 *
 * <p>作为弹出层使用时由调用方定位（{@link #openAt}），根节点只负责把它排在子控件之上。
 */
public class MenuList extends Container {

    /** 菜单项。 */
    public static class Entry {
        public Component label;
        @Nullable
        public ResourceLocation icon;
        /**
         * **图集精灵**（方块贴图预览用）。
         *
         * <p>⚠ 与 {@link #icon} 不是一回事：{@code icon} 是**独立贴图文件**（UV 0..16），
         * 而方块贴图在**图集**里。用 {@code icon} 画方块贴图会画出图集左上角那 16×16。
         * 两者都有时优先画 sprite。
         */
        @Nullable
        public net.minecraft.client.renderer.texture.TextureAtlasSprite sprite;
        public boolean enabled = true;
        /** 前面是否画勾（当前选中项）。 */
        public boolean checked;
        @Nullable
        public String shortcut;
        @Nullable
        public Runnable action;
        /** 点击后是否关闭菜单。 */
        public boolean closeOnClick = true;
        /** 是否为分隔条（忽略其它字段）。 */
        public boolean separator;
        /** 是否为纯文字标题/副标题（不画按钮底、不响应悬停/点击）。 */
        public boolean plain;
        /** 行首强调色（0 = 用主题色）。 */
        public int accent;

        public Entry(final Component label, @Nullable final Runnable action) {
            this.label = label;
            this.action = action;
        }

        public static Entry of(final String labelKey, final Runnable action) {
            return new Entry(Component.translatable(labelKey), action);
        }

        public static Entry separator() {
            final Entry e = new Entry(Component.empty(), null);
            e.separator = true;
            e.enabled = false;
            return e;
        }

        /** 纯文字标题/副标题：只用文字显示，不画按钮底。 */
        public static Entry header(final Component label) {
            final Entry e = new Entry(label, null);
            e.enabled = false;
            e.plain = true;
            return e;
        }

        public static Entry header(final String labelKey) {
            return header(Component.translatable(labelKey));
        }

        public Entry icon(@Nullable final ResourceLocation texture) {
            this.icon = texture;
            return this;
        }

        /** 带**图集精灵**（方块贴图预览）。见 {@link #sprite} 字段上的警告。 */
        public Entry sprite(
                @Nullable final net.minecraft.client.renderer.texture.TextureAtlasSprite value) {
            this.sprite = value;
            return this;
        }

        public Entry checked(final boolean value) {
            this.checked = value;
            return this;
        }

        public Entry enabled(final boolean value) {
            this.enabled = value;
            return this;
        }

        public Entry shortcut(final String value) {
            this.shortcut = value;
            return this;
        }

        public Entry accent(final int argb) {
            this.accent = argb;
            return this;
        }
    }

    public final List<Entry> entries = new ArrayList<>();
    public int entryH = 12;
    public int itemGap = 1;
    /** 列表宽度（0 = 自动）。 */
    public int fixedWidth;

    public MenuList(final int width) {
        this.fixedWidth = width;
        this.prefW = width > 0 ? width : AUTO;
        this.prefH = AUTO;
        this.layout = Layouts.vbox(2, itemGap);
        this.padLeft = 2;
        this.padRight = 2;
        this.padTop = 2;
        this.padBottom = 2;
    }

    public MenuList add(final Entry entry) {
        entries.add(entry);
        children.clear();
        return this;
    }

    public MenuList addAll(final List<Entry> list) {
        entries.addAll(list);
        children.clear();
        return this;
    }

    public void clearEntries() {
        entries.clear();
        children.clear();
    }

    /** 弹出层的定位。 */
    public MenuList openAt(final int px, final int py) {
        this.x = px;
        this.y = py;
        this.w = fixedWidth > 0 ? fixedWidth : 90;
        this.h = height();
        rebuild();
        return this;
    }

    /** 列表总高度（弹出定位用；与 {@link #openAt} 用同一份计算，避免两处各算一遍差一像素）。 */
    public int height() {
        return Math.max(1, entries.size() * (entryH + itemGap) + padTop + padBottom);
    }

    private void rebuild() {
        children.clear();
        for (final Entry entry : entries) {
            final MenuRow row = new MenuRow(entry, this);
            row.parent = this;
            children.add(row);
        }
    }

    @Override
    public void measure(final UiContext ctx) {
        if (fixedWidth <= 0) {
            int max = 40;
            for (final Entry e : entries) {
                max = Math.max(max, ctx.textW(e.label.getString()) + 22 + (e.shortcut != null ? ctx.textW(e.shortcut) : 0));
            }
            w = max + padLeft + padRight;
        } else {
            w = fixedWidth;
        }
        h = height();
    }

    @Override
    public void render(final UiContext ctx, final GuiGraphics g) {
        UiDraw.rect(g, x + 1, y + 2, w, h, 0x66000000);
        UiDraw.panelTexture(g, UiTextures.PANEL_DARK, x, y, w, h, 0xFFFFFFFF);
        renderChildren(ctx, g);
    }

    /** 一行的点击处理由 {@link MenuRow} 负责，外观/按下反馈与 {@link Button} 完全一致。 */
    static class MenuRow extends Widget {
        private static final double SWEEP_SECONDS = 0.16;
        private static final double FADE_SECONDS = 0.20;

        private final Entry entry;
        private final MenuList owner;
        private final Anim hover = Anim.of(0.0).speed(20.0);
        private boolean held;
        private double sweepClock = -1.0;

        MenuRow(final Entry entry, final MenuList owner) {
            this.entry = entry;
            this.owner = owner;
            this.prefW = FILL;
            this.prefH = owner.entryH;
        }

        @Override
        public void update(final UiContext ctx, final double dt) {
            // 用屏幕几何直接判悬停，保证弹出菜单出现后立刻跟手高亮。
            final boolean over = !entry.plain && entry.enabled
                    && ctx.mouseX >= x && ctx.mouseX < x + w
                    && ctx.mouseY >= y && ctx.mouseY < y + h;
            hover.to(over ? 1.0 : 0.0).tick(ctx.animations, Math.min(dt, 0.05));
            if (sweepClock >= 0.0) {
                sweepClock += ctx.animations ? dt : SWEEP_SECONDS + FADE_SECONDS + 1.0;
                if (sweepClock > SWEEP_SECONDS + FADE_SECONDS) {
                    sweepClock = -1.0;
                }
            }
        }

        @Override
        public boolean mouseDown(final UiContext ctx, final double mx, final double my, final int button) {
            if (!entry.enabled || button != 0 || entry.separator || entry.plain) {
                return true;
            }
            held = true;
            return true;
        }

        @Override
        public void mouseUp(final UiContext ctx, final double mx, final double my, final int button) {
            final boolean wasPressed = held;
            held = false;
            if (!entry.enabled || button != 0 || entry.separator || entry.plain) {
                return;
            }
            final boolean inside = ctx.mouseX >= x && ctx.mouseX < x + w
                    && ctx.mouseY >= y && ctx.mouseY < y + h;
            if (!wasPressed || !inside) {
                return;
            }
            sweepClock = 0.0;
            if (entry.action != null) {
                entry.action.run();
            }
            if (entry.closeOnClick && ctx.root != null) {
                ctx.root.closePopup();
            }
        }

        @Override
        public void render(final UiContext ctx, final GuiGraphics g) {
            final UiTheme th = ctx.theme;
            if (entry.separator) {
                UiDraw.rect(g, x, y + h / 2, w, 1, th.borderSoft);
                return;
            }
            if (entry.plain) {
                UiDraw.text(g, ctx.font, UiDraw.ellipsize(ctx.font, entry.label.getString(),
                                w - 8, th.fontScale),
                        x + 4, textY(ctx, y, h), th.textDim, th.fontScale, false);
                return;
            }
            // ---- 与 Button 同一套绘制：普通/悬停/按下/禁用/扫光 ----
            final boolean sunk = held;
            final int vy = sunk ? y + 1 : y;
            final int vh = sunk ? Math.max(1, h - 1) : h;
            if (sunk) {
                UiDraw.rect(g, x, y, w, 1, 0x66000000);
            }
            if (!entry.enabled) {
                UiDraw.buttonTexture(g, UiTextures.BUTTON_DISABLED, x, vy, w, vh, 0xFFFFFFFF);
            } else if (sunk) {
                UiDraw.buttonTexture(g, UiTextures.BUTTON_PRESSED, x, vy, w, vh, 0xFFFFFFFF);
            } else {
                UiDraw.buttonTexture(g, UiTextures.BUTTON_NORMAL, x, vy, w, vh, 0xFFFFFFFF);
                if (hover.value() > 0.001f) {
                    final int a = Math.max(0, Math.min(255, Math.round(hover.f() * 235.0f)));
                    UiDraw.buttonTexture(g, UiTextures.BUTTON_HOVER, x, vy, w, vh,
                            (a << 24) | 0xFFFFFF);
                }
            }
            if (sweepClock >= 0.0) {
                final float progress = sweepClock <= SWEEP_SECONDS
                        ? (float) Math.min(1.0, sweepClock / SWEEP_SECONDS) : 1.0f;
                final float alpha = sweepClock <= SWEEP_SECONDS ? 1.0f
                        : (float) Math.max(0.0,
                        1.0 - (sweepClock - SWEEP_SECONDS) / FADE_SECONDS);
                if (progress > 0.0f && alpha > 0.01f) {
                    UiDraw.rect(g, x, vy, Math.round(w * progress), vh,
                            UiDraw.fade(th.sweep, alpha));
                }
            }
            final int accent = entry.accent != 0 ? entry.accent : th.accentHover;
            if (entry.checked) {
                UiDraw.rect(g, x, vy, 2, vh, accent);
            }
            int tx = x + 4;
            // ⚠ 优先画**图集精灵**（方块贴图是图集里的一小块）。
            if (entry.sprite != null) {
                UiDraw.sprite(g, entry.sprite, tx, vy + (vh - 8) / 2, 8, 0xFFFFFFFF);
                tx += 10;
            } else if (entry.icon != null) {
                UiDraw.icon(g, entry.icon, tx, vy + (vh - 8) / 2, 8, 0xFFFFFFFF);
                tx += 10;
            }
            if (entry.checked) {
                UiDraw.check(g, tx, vy + 2, vh - 4, vh - 4, th.ok);
                tx += vh - 3;
            }
            final int shortcutW = entry.shortcut == null ? 0 : ctx.textW(entry.shortcut) + 4;
            final int color = entry.enabled ? 0xFFFFFFFF : th.textDisabled;
            UiDraw.text(g, ctx.font, UiDraw.ellipsize(ctx.font, entry.label.getString(),
                            w - (tx - x) - shortcutW - 4, th.fontScale),
                    tx, textY(ctx, vy, vh), color, th.fontScale, false);
            if (entry.shortcut != null) {
                UiDraw.textRight(g, ctx.font, entry.shortcut, x + w - 4, textY(ctx, vy, vh),
                        th.textDim, th.fontScale, false);
            }
        }
    }
}
