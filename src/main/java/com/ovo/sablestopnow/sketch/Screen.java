package com.ovo.sablestopnow.sketch;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 一个文字特征上的**自绘画布**。
 *
 * <p>屏幕不是 CC 的字符终端：它由本模组渲染在模型平面上，CC 只是写入端。
 * 坐标使用虚拟像素，原点在左上角，x 向右、y 向下；默认高度 32，
 * 宽度由平面的物理宽高比推出（见 {@link #widthFor(double, double)}）。
 *
 * <p>所有图元按追加顺序渲染，后画覆盖先画。{@link Mode#SUB} 第一版是
 * “用背景色重绘”的擦除，不是真正的离屏逐像素合成；这要求屏幕通常有不透明背景。
 *
 * <p>不可变：每次绘制返回新实例，客户端渲染拿到后只读。这样网络/NBT 快照不会
 * 被工作副本后续修改污染。
 */
public record Screen(int width, int height, int backgroundArgb, List<Op> ops) {

    public static final int MIN_SIZE = 8;
    public static final int MAX_SIZE = 256;
    public static final int DEFAULT_HEIGHT = 32;
    public static final int MAX_OPS = 1024;
    public static final int MAX_TEXT = 4096;
    /** 默认透明：文字特征刚变成屏幕、CC 程序还没 clear 时，不应出现黑底。 */
    public static final int DEFAULT_BACKGROUND = 0x00000000;

    public Screen {
        width = (int) clamp(width, MIN_SIZE, MAX_SIZE);
        height = (int) clamp(height, MIN_SIZE, MAX_SIZE);
        final int bg = backgroundArgb;
        final List<Op> copy = new ArrayList<>();
        if (ops != null) {
            for (final Op op : ops) {
                if (op != null && copy.size() < MAX_OPS) {
                    copy.add(op);
                }
            }
        }
        ops = List.copyOf(copy);
        // 旧版本默认背景是 0xFF101018；迁移成透明，避免文字特征刚变成屏幕时
        // 被旧存档里的黑底盖住。HUD 显式 clear 的深色不受影响。
        backgroundArgb = bg == 0xFF101018 ? 0 : bg;
    }

    /** 空白屏幕（默认透明背景）。 */
    public static Screen blank() {
        return new Screen(64, DEFAULT_HEIGHT, DEFAULT_BACKGROUND, List.of());
    }

    /** 按物理矩形算虚拟宽度：保持像素近似正方形。 */
    public static int widthFor(final double w, final double h) {
        if (!Double.isFinite(w) || !Double.isFinite(h) || w <= 0.0 || h <= 0.0) {
            return 64;
        }
        final long raw = Math.round(DEFAULT_HEIGHT * (w / h));
        return (int) clamp(raw, MIN_SIZE, MAX_SIZE);
    }

    /**
     * 旧文字首次变成屏幕时，把原来的纯文字保留成一条文字图元。
     */
    public static Screen fromText(final String text, final int argb, final double scale,
                                  final double w, final double h) {
        final int cw = widthFor(w, h);
        final int ch = DEFAULT_HEIGHT;
        final double size = Math.max(1.0, Math.min(256.0,
                8.0 * (Double.isFinite(scale) ? scale : 1.0)));
        final String body = text == null ? "" : text;
        final List<Op> ops = body.isEmpty()
                ? List.of()
                : List.of(new TextOp(0, 0, body, argb, size, false));
        return new Screen(cw, ch, DEFAULT_BACKGROUND, ops);
    }

    public Screen withBackground(final int argb) {
        return new Screen(width, height, argb, ops);
    }

    public Screen cleared(final int argb) {
        return new Screen(width, height, argb, List.of());
    }

    public Screen resized(final int newWidth, final int newHeight) {
        return new Screen(newWidth, newHeight, backgroundArgb, ops);
    }

    /** 追加图元；超过上限返回自身（调用方用 {@link #canAppend()} 判断）。 */
    public Screen append(final Op op) {
        if (op == null || ops.size() >= MAX_OPS) {
            return this;
        }
        final List<Op> next = new ArrayList<>(ops.size() + 1);
        next.addAll(ops);
        next.add(op);
        return new Screen(width, height, backgroundArgb, next);
    }

    public boolean canAppend() {
        return ops.size() < MAX_OPS;
    }

    // ============ NBT ============

    public CompoundTag save() {
        final CompoundTag tag = new CompoundTag();
        tag.putInt("w", width);
        tag.putInt("h", height);
        tag.putInt("bg", backgroundArgb);
        final ListTag list = new ListTag();
        for (final Op op : ops) {
            final CompoundTag c = new CompoundTag();
            switch (op) {
                case TextOp t -> {
                    c.putString("type", "text");
                    c.putDouble("x", t.x());
                    c.putDouble("y", t.y());
                    c.putString("text", t.text());
                    c.putInt("argb", t.argb());
                    c.putDouble("size", t.size());
                    c.putBoolean("vertical", t.vertical());
                }
                case RectOp r -> {
                    c.putString("type", "rect");
                    c.putDouble("x", r.x());
                    c.putDouble("y", r.y());
                    c.putDouble("w", r.w());
                    c.putDouble("h", r.h());
                    c.putInt("argb", r.argb());
                    c.putString("mode", r.mode().id());
                }
                case PointOp p -> {
                    c.putString("type", "point");
                    c.putDouble("x", p.x());
                    c.putDouble("y", p.y());
                    c.putDouble("size", p.size());
                    c.putInt("argb", p.argb());
                    c.putString("mode", p.mode().id());
                }
                case LineOp l -> {
                    c.putString("type", "line");
                    c.putDouble("x1", l.x1());
                    c.putDouble("y1", l.y1());
                    c.putDouble("x2", l.x2());
                    c.putDouble("y2", l.y2());
                    c.putInt("argb", l.argb());
                    c.putDouble("thickness", l.thickness());
                    c.putString("mode", l.mode().id());
                }
            }
            list.add(c);
        }
        tag.put("ops", list);
        return tag;
    }

    public static Screen load(final CompoundTag tag) {
        if (tag == null) {
            return null;
        }
        try {
            final int w = tag.contains("w") ? tag.getInt("w") : 64;
            final int h = tag.contains("h") ? tag.getInt("h") : DEFAULT_HEIGHT;
            final int bg = tag.contains("bg") ? tag.getInt("bg") : DEFAULT_BACKGROUND;
            final List<Op> ops = new ArrayList<>();
            for (final Tag raw : tag.getList("ops", Tag.TAG_COMPOUND)) {
                if (!(raw instanceof final CompoundTag c) || ops.size() >= MAX_OPS) {
                    continue;
                }
                final Op op = readOp(c);
                if (op != null) {
                    ops.add(op);
                }
            }
            return new Screen(w, h, bg, ops);
        } catch (final RuntimeException e) {
            return null;
        }
    }

    private static Op readOp(final CompoundTag c) {
        final String type = c.getString("type");
        return switch (type) {
            case "text" -> new TextOp(c.getDouble("x"), c.getDouble("y"),
                    c.getString("text"), c.getInt("argb"),
                    c.contains("size") ? c.getDouble("size") : 8.0,
                    c.getBoolean("vertical"));
            case "rect" -> new RectOp(c.getDouble("x"), c.getDouble("y"),
                    c.getDouble("w"), c.getDouble("h"), c.getInt("argb"),
                    Mode.fromId(c.getString("mode")));
            case "point" -> new PointOp(c.getDouble("x"), c.getDouble("y"),
                    c.contains("size") ? c.getDouble("size") : 1.0,
                    c.getInt("argb"), Mode.fromId(c.getString("mode")));
            case "line" -> new LineOp(c.getDouble("x1"), c.getDouble("y1"),
                    c.getDouble("x2"), c.getDouble("y2"), c.getInt("argb"),
                    c.contains("thickness") ? c.getDouble("thickness") : 1.0,
                    Mode.fromId(c.getString("mode")));
            default -> null;
        };
    }

    // ============ 图元 ============

    public enum Mode {
        OVER("over"),
        SUB("sub");

        private final String id;

        Mode(final String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        public static Mode fromId(final String value) {
            if (value != null) {
                final String key = value.toLowerCase(Locale.ROOT);
                if ("sub".equals(key) || "subtract".equals(key) || "erase".equals(key)
                        || "相消".equals(key) || "擦除".equals(key)) {
                    return SUB;
                }
            }
            return OVER;
        }
    }

    public sealed interface Op permits TextOp, RectOp, PointOp, LineOp {
    }

    public record TextOp(double x, double y, String text, int argb, double size,
                         boolean vertical) implements Op {
        public TextOp {
            text = text == null ? "" : (text.length() > MAX_TEXT
                    ? text.substring(0, MAX_TEXT) : text);
            size = clampFinite(size, 1.0, 256.0, 8.0);
            argb = normalizeArgb(argb);
        }
    }

    public record RectOp(double x, double y, double w, double h, int argb,
                         Mode mode) implements Op {
        public RectOp {
            mode = mode == null ? Mode.OVER : mode;
            argb = normalizeArgb(argb);
        }
    }

    public record PointOp(double x, double y, double size, int argb,
                          Mode mode) implements Op {
        public PointOp {
            size = clampFinite(size, 0.5, 64.0, 1.0);
            mode = mode == null ? Mode.OVER : mode;
            argb = normalizeArgb(argb);
        }
    }

    public record LineOp(double x1, double y1, double x2, double y2, int argb,
                         double thickness, Mode mode) implements Op {
        public LineOp {
            thickness = clampFinite(thickness, 0.5, 64.0, 1.0);
            mode = mode == null ? Mode.OVER : mode;
            argb = normalizeArgb(argb);
        }
    }

    // ============ 工具 ============

    /** CC 通常传 0xRRGGBB；alpha=0 时自动补不透明，避免“传了颜色却看不见”。 */
    public static int normalizeArgb(final int argb) {
        return (argb & 0xFF000000) == 0 ? (argb | 0xFF000000) : argb;
    }

    public static double clampFinite(final double v, final double min, final double max,
                                     final double fallback) {
        if (!Double.isFinite(v)) {
            return fallback;
        }
        return Math.max(min, Math.min(max, v));
    }

    public static long clamp(final long v, final long min, final long max) {
        return Math.max(min, Math.min(max, v));
    }
}
