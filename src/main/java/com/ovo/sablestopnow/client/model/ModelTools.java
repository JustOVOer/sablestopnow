package com.ovo.sablestopnow.client.model;

/** 模型模式的功能（上边栏标签页里的按钮）。 */
public final class ModelTools {

    /** 没有在跑功能（纯浏览/选中）。 */
    public static final String NONE = "none";
    /** 正视此面。 */
    public static final String NORMAL_TO = "normal_to";
    /** 放置可控施力点。 */
    public static final String FORCE = "force";
    /**
     * 草图模式（SolidWorks 式建模的第一层）。
     *
     * <p>它和其它工具不同：其它工具都是「选几个参考 → 点完成」，
     * 草图是进入一个<b>持续编辑的环境</b>（有自己的一套绘制工具、自己的输入路由）。
     * 所以它的 {@link #minRefs} 是 1（只需要先选中一个结构），
     * 真正的交互全部由 {@code SketchMode} 接管。
     */
    public static final String SKETCH = "sketch";
    /**
     * 拉伸（把一张草图的闭合轮廓变成实体）。
     */
    public static final String EXTRUDE = "extrude";

    /** **基准面特征**（item 7）：点一个模型面 + 设距离 ⇒ 新建基准面 ✓ */
    public static final String PLANE = "plane";

    /** **功能触发点**。 */
    public static final String TRIGGER = "trigger";

    /** **模型动画**。 */
    public static final String ANIMATION = "animation";

    /** **文字特征**。 */
    public static final String TEXT = "text";

    /** **圆角特征**（item 8）。 */
    public static final String FILLET = "fillet";

    /** item 9: mirror */
    public static final String MIRROR = "mirror";

    /** item 10: pattern */
    public static final String PATTERN = "pattern";

    /** **克隆**。 */
    public static final String CLONE = "clone";

    /** **放置实例**（P4）：快捷放置预览，Q/E/R 旋转，左键确认/Esc 取消。 */
    public static final String PLACE = "placement";

    /** **新装配配合选点**（P5）：由 {@code AssemblyMateUi} 接管左键选几何。 */
    public static final String MATE_PICK = "assembly_mate";

    /** 上边栏的标签页分组。 */
    public static final String TAB_PART = "part";
    public static final String TAB_ASSEMBLY = "assembly";
    public static final String TAB_MODEL = "model";
    public static final String TAB_VIEW = "view";
    /**
     * **验证类功能**的统一入口。
     */
    public static final String TAB_DEBUG = "debug";

    private ModelTools() {
    }

    public static String titleKey(final String tool) {
        return switch (tool) {
            case NORMAL_TO -> "model.tool.normal_to";
            case FORCE -> "model.tool.force";
            case SKETCH -> "model.tool.sketch";
            case EXTRUDE -> "model.tool.extrude";
            case TRIGGER -> "model.tool.trigger";
            case ANIMATION -> "model.tool.animation";
            case TEXT -> "model.tool.text";
            case CLONE -> "model.tool.clone";
            case PLACE -> "part.placement.title";
            case MATE_PICK -> "part.mate.title";
            default -> "model.tool.none";
        };
    }

    public static String hintKey(final String tool) {
        return switch (tool) {
            case NORMAL_TO -> "model.tool.normal_to.hint";
            case FORCE -> "model.tool.force.hint";
            case SKETCH -> "model.tool.sketch.hint";
            case EXTRUDE -> "model.tool.extrude.hint";
            case TRIGGER -> "model.tool.trigger.hint";
            case ANIMATION -> "model.tool.animation.hint";
            case TEXT -> "model.tool.text.hint";
            case CLONE -> "model.tool.clone.hint";
            case PLACE -> "part.placement.title";
            case MATE_PICK -> "part.mate.hint_pick";
            default -> "model.tool.none.hint";
        };
    }

    /** 该功能需要的参考数量下限。 */
    public static int minRefs(final String tool) {
        return switch (tool) {
            case FORCE, NORMAL_TO, SKETCH -> 1;
            case EXTRUDE -> 1;
            default -> 0;
        };
    }

    /** 该功能需要的参考数量上限（-1 = 不限）。 */
    public static int maxRefs(final String tool) {
        return switch (tool) {
            case NORMAL_TO, FORCE, SKETCH, EXTRUDE -> minRefs(tool);
            default -> 0;
        };
    }
}
