package com.ovo.sablestopnow.client.anim;

import com.ovo.sablestopnow.anim.AnimGroupRef;
import com.ovo.sablestopnow.anim.Animation;
import com.ovo.sablestopnow.anim.AnimationClientState;
import com.ovo.sablestopnow.anim.AnimationInput;
import com.ovo.sablestopnow.anim.AnimationMath;
import com.ovo.sablestopnow.anim.AnimationMode;
import com.ovo.sablestopnow.anim.AnimationNetworking;
import com.ovo.sablestopnow.anim.ModelGroups;
import com.ovo.sablestopnow.client.gui.lib.Button;
import com.ovo.sablestopnow.client.gui.lib.Checkbox;
import com.ovo.sablestopnow.client.gui.lib.Cmd;
import com.ovo.sablestopnow.client.gui.lib.Container;
import com.ovo.sablestopnow.client.gui.lib.Label;
import com.ovo.sablestopnow.client.gui.lib.Layouts;
import com.ovo.sablestopnow.client.gui.lib.Prop;
import com.ovo.sablestopnow.client.gui.lib.Separator;
import com.ovo.sablestopnow.client.gui.lib.Slider;
import com.ovo.sablestopnow.client.gui.lib.UiField;
import com.ovo.sablestopnow.client.gui.lib.Widget;
import com.ovo.sablestopnow.client.model.FeatureHover;
import com.ovo.sablestopnow.client.model.FeatureNames;
import com.ovo.sablestopnow.client.model.ModelMode;
import com.ovo.sablestopnow.client.model.ModelTools;
import com.ovo.sablestopnow.client.model.ModelUi;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidClientState;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4d;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 动画编辑器（左栏 + 树上的“编辑/删除”动作 + 模型视图拾取）。
 *
 * <p>状态刻意放在静态字段里：左栏会随签名重建，控件不能持有业务状态。
 * 数值字段绑的是具名 {@link Prop}，面板重建不会丢正在编辑的值。
 *
 * <p>当前版本（P2 UI 第一版）覆盖：模式/输入/输出、组勾选（可展开看特征）、
 * 状态2（中心/轴对齐/旋转/平移/缩放）、时间、贝塞尔四参数、预览滑块、完成/取消。
 * 频道（Create 红石）在 P4 加；曲线手柄控件与 gizmo/线框预览随后。
 */
public final class AnimUi {

    private static final String CMD_RX = "anim.rx";
    private static final String CMD_RY = "anim.ry";
    private static final String CMD_RZ = "anim.rz";
    private static final String CMD_FRX = "anim.frx";
    private static final String CMD_FRY = "anim.fry";
    private static final String CMD_FRZ = "anim.frz";
    private static final String CMD_FTX = "anim.ftx";
    private static final String CMD_FTY = "anim.fty";
    private static final String CMD_FTZ = "anim.ftz";
    private static final String CMD_TX = "anim.tx";
    private static final String CMD_TY = "anim.ty";
    private static final String CMD_TZ = "anim.tz";
    private static final String CMD_SX = "anim.sx";
    private static final String CMD_SY = "anim.sy";
    private static final String CMD_SZ = "anim.sz";
    private static final String CMD_T12 = "anim.time12";
    private static final String CMD_T21 = "anim.time21";
    private static final String CMD_BX1 = "anim.bx1";
    private static final String CMD_BY1 = "anim.by1";
    private static final String CMD_BX2 = "anim.bx2";
    private static final String CMD_BY2 = "anim.by2";
    private static final String CMD_PREVIEW = "anim.preview";

    private static final Prop<Double> P_RX = Prop.of(CMD_RX, 0.0);
    private static final Prop<Double> P_RY = Prop.of(CMD_RY, 0.0);
    private static final Prop<Double> P_RZ = Prop.of(CMD_RZ, 0.0);
    private static final Prop<Double> P_FRX = Prop.of(CMD_FRX, 0.0);
    private static final Prop<Double> P_FRY = Prop.of(CMD_FRY, 0.0);
    private static final Prop<Double> P_FRZ = Prop.of(CMD_FRZ, 0.0);
    private static final Prop<Double> P_FTX = Prop.of(CMD_FTX, 0.0);
    private static final Prop<Double> P_FTY = Prop.of(CMD_FTY, 0.0);
    private static final Prop<Double> P_FTZ = Prop.of(CMD_FTZ, 0.0);
    private static final Prop<Double> P_TX = Prop.of(CMD_TX, 0.0);
    private static final Prop<Double> P_TY = Prop.of(CMD_TY, 0.0);
    private static final Prop<Double> P_TZ = Prop.of(CMD_TZ, 0.0);
    private static final Prop<Double> P_SX = Prop.of(CMD_SX, 1.0);
    private static final Prop<Double> P_SY = Prop.of(CMD_SY, 1.0);
    private static final Prop<Double> P_SZ = Prop.of(CMD_SZ, 1.0);
    private static final Prop<Double> P_T12 = Prop.of(CMD_T12, 0.5);
    private static final Prop<Double> P_T21 = Prop.of(CMD_T21, 0.5);
    private static final Prop<Double> P_BX1 = Prop.of(CMD_BX1, 0.42);
    private static final Prop<Double> P_BY1 = Prop.of(CMD_BY1, 0.0);
    private static final Prop<Double> P_BX2 = Prop.of(CMD_BX2, 0.58);
    private static final Prop<Double> P_BY2 = Prop.of(CMD_BY2, 1.0);
    private static final Prop<Double> P_PREVIEW = Prop.of(CMD_PREVIEW, 1.0);
    private static final Prop<String> P_CH1 = Prop.of("anim.ch1", "");
    private static final Prop<String> P_CH2 = Prop.of("anim.ch2", "");
    private static final Prop<String> P_CHNAME = Prop.of("anim.chName", "");
    private static final Prop<String> P_CCNAME = Prop.of("anim.ccName", "");

    private static boolean editing;
    @Nullable
    private static UUID editingId;
    @Nullable
    private static UUID body;
    private static boolean invalid;
    private static AnimationMode mode = AnimationMode.TOGGLE;
    private static AnimationInput input = AnimationInput.MANUAL;
    private static boolean output;
    private static String channel1 = "";
    private static String channel2 = "";
    private static String channelName = "";
    /** CC 外设里调用的注册名；空 = 自动用 anim_<nameNo>。 */
    private static String ccName = "";
    private static double[] frame = AnimationMath.IDENTITY_FRAME.clone();
    private static double pivotX;
    private static double pivotY;
    private static double pivotZ;
    private static boolean pivotAuto = true;
    private static int pendingAxis = -1;
    private static final Set<Long> selected = new LinkedHashSet<>();
    private static final Set<Long> expanded = new LinkedHashSet<>();
    @Nullable
    private static List<Solid.Placed> groupSource;
    @Nullable
    private static ModelGroups.Body groups;
    private static double previewT = 1.0;

    private static double rx;
    private static double ry;
    private static double rz;
    // 物体坐标系相对全局的旋转/平移（与上面“物体相对物体坐标系”分开）
    private static double frx;
    private static double fry;
    private static double frz;
    private static double ftx;
    private static double fty;
    private static double ftz;
    private static double tx;
    private static double ty;
    private static double tz;
    private static double sx = 1.0;
    private static double sy = 1.0;
    private static double sz = 1.0;
    private static double time12 = 0.5;
    private static double time21 = 0.5;
    private static double bx1 = 0.42;
    private static double by1 = 0.0;
    private static double bx2 = 0.58;
    private static double by2 = 1.0;

    private AnimUi() {
    }

    // ================================================================
    // 入口
    // ================================================================

    public static boolean isEditing() {
        return editing;
    }

    @Nullable
    public static UUID editingId() {
        return editingId;
    }

    public static void beginNew(final UUID bodyId) {
        // 切换/新建前先把当前编辑提交，避免“编辑另一个动画后旧改动丢失”。
        if (editing) {
            commit();
        }
        editing = true;
        editingId = null;
        body = bodyId;
        invalid = false;
        mode = AnimationMode.TOGGLE;
        input = AnimationInput.MANUAL;
        output = false;
        channel1 = "";
        channel2 = "";
        channelName = "";
        ccName = "anim_" + (bodyId == null ? 1 : nextNameNo(bodyId));
        frame = AnimationMath.IDENTITY_FRAME.clone();
        pivotAuto = true;
        pivotX = pivotY = pivotZ = 0.0;
        pendingAxis = -1;
        selected.clear();
        expanded.clear();
        previewT = 1.0;
        rx = ry = rz = 0.0;
        frx = fry = frz = 0.0;
        ftx = fty = ftz = 0.0;
        tx = ty = tz = 0.0;
        sx = sy = sz = 1.0;
        time12 = 0.5;
        time21 = 0.5;
        bx1 = 0.42;
        by1 = 0.0;
        bx2 = 0.58;
        by2 = 1.0;
        groups = null;
        groupSource = null;
        ensureGroups();
        pushProps();
        ModelUi.startTool(ModelTools.ANIMATION);
    }

    /** 从树里编辑已有动画；无效动画会清空选择并要求重选。 */
    public static void edit(Animation animation) {
        if (animation == null) {
            return;
        }
        // 从一棵树行切到另一行时先保存当前编辑；否则旧改动只会等退出
        // 模型视图时才提交，重开读到的还是旧数据。
        if (editing) {
            commit();
        }
        // 树行里的 Animation 可能是提交前的旧快照；优先用刚更新的本地镜像。
        final Animation latest = AnimationClientState.byId(animation.id());
        if (latest != null) {
            animation = latest;
        }
        editing = true;
        editingId = animation.id();
        body = animation.body();
        invalid = !animation.valid();
        mode = animation.mode();
        input = animation.input();
        output = animation.output();
        channel1 = animation.channelItem();
        channel2 = animation.channelItem2();
        channelName = animation.channelName();
        ccName = animation.ccNameOrDefault();
        frame = animation.frame().clone();
        pivotAuto = false;
        pivotX = animation.px();
        pivotY = animation.py();
        pivotZ = animation.pz();
        pendingAxis = -1;
        selected.clear();
        expanded.clear();
        previewT = 1.0;
        rx = animation.rx();
        ry = animation.ry();
        rz = animation.rz();
        frx = animation.frx();
        fry = animation.fry();
        frz = animation.frz();
        ftx = animation.ftx();
        fty = animation.fty();
        ftz = animation.ftz();
        // 旧数据把“点面对齐”的结果存在 frame 矩阵里；编辑器统一折算成
        // frx/fry/frz（输入框能显示），base frame 置单位阵。
        normalizeFrameAngles();
        tx = animation.tx();
        ty = animation.ty();
        tz = animation.tz();
        sx = animation.sx();
        sy = animation.sy();
        sz = animation.sz();
        time12 = animation.time12();
        time21 = animation.time21();
        bx1 = animation.bx1();
        by1 = animation.by1();
        bx2 = animation.bx2();
        by2 = animation.by2();
        groups = null;
        groupSource = null;
        ensureGroups();
        if (groups != null && !invalid) {
            final int[] match = groups.match(animation.groups());
            boolean missing = false;
            for (final int id : match) {
                if (id < 0) {
                    missing = true;
                } else {
                    selected.add(groups.components().get(id).fingerprint());
                }
            }
            if (missing || selected.isEmpty()) {
                selected.clear();
                invalid = true;
            }
        } else {
            selected.clear();
            invalid = true;
        }
        pushProps();
        ModelUi.startTool(ModelTools.ANIMATION);
        ModelUi.forceRefreshLeft();
    }

    public static void cancel() {
        editing = false;
        editingId = null;
        ModelUi.clearTreeSelection();
        body = null;
        invalid = false;
        pendingAxis = -1;
        selected.clear();
        expanded.clear();
        groups = null;
        groupSource = null;
    }

    /** 底部「完成」。 */
    public static void commit() {
        // 点“完成”时焦点可能还在数值框里；先提交编辑框，否则读到的是旧值。
        com.ovo.sablestopnow.client.gui.lib.Ui.commitPendingText();
        ensureGroups();
        if (body == null) {
            ModelMode.prompt("model.anim.no_body");
            return;
        }
        if (groups == null) {
            ModelMode.prompt("model.anim.groups_not_ready");
            return;
        }
        final List<Integer> ids = selectedComponents();
        if (ids.isEmpty()) {
            ModelMode.prompt("model.anim.pick_group_first");
            return;
        }
        final List<AnimGroupRef> refs = new ArrayList<>();
        for (final int id : ids) {
            final ModelGroups.Component c = groups.components().get(id);
            refs.add(new AnimGroupRef(c.fingerprint(), c.tris(), c.bbox(),
                    c.featureIds(), c.centroid()));
        }
        final double[] pivot = groups.pivotOf(ids.stream().mapToInt(Integer::intValue).toArray());
        // 附件：源特征在所选组里的触发点/文字，归到本动画（Q8/文字跟随）
        final java.util.Set<UUID> selectedFeatures = new java.util.HashSet<>();
        for (final int id : ids) {
            selectedFeatures.addAll(groups.components().get(id).featureIds());
        }
        final List<UUID> attachedTriggers = new ArrayList<>();
        final List<UUID> attachedTexts = new ArrayList<>();
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level != null) {
            // P3：owner 是零件定义 id；附件只能来自同一定义（跨定义引用已禁止）。
            for (final Solid s : SolidClientState.ofPart(body)) {
                if (s.isTrigger()) {
                    final UUID src = s.trigger().sourceSolid();
                    if (src != null && selectedFeatures.contains(src)) {
                        attachedTriggers.add(s.id());
                    }
                } else if (s.isText()) {
                    final UUID src = s.textShape().sourceSolid();
                    if (src != null && selectedFeatures.contains(src)) {
                        attachedTexts.add(s.id());
                    }
                }
            }
        }
        final Animation old = editingId == null ? null : AnimationClientState.byId(editingId);
        final Animation result = new Animation(
                editingId == null ? UUID.randomUUID() : editingId,
                body,
                old == null ? 0 : old.nameNo(),
                old == null ? 0 : old.order(),
                refs,
                pivot[0], pivot[1], pivot[2], frame,
                frx, fry, frz, ftx, fty, ftz,
                rx, ry, rz, tx, ty, tz, sx, sy, sz,
                time12, time21, bx1, by1, bx2, by2,
                mode, input, output, channel1, channel2, channelName,
                attachedTriggers, attachedTexts,
                true, 0.0, ccName);
        if (editingId == null) {
            AnimationNetworking.sendCreate(result);
        } else {
            AnimationNetworking.sendUpdate(result);
        }
        // 立刻替换本地镜像：下一帧重开编辑器就应看到新值，不等服务端回包。
        AnimationClientState.applyLocal(result);
        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                "[anim] commit id={} body={} groups={} mode={} input={} output={} ch={}/{} name={} "
                        + "fr=({},{},{}) ft=({},{},{}) r=({},{},{}) t=({},{},{}) s=({},{},{})",
                result.id().toString().substring(0, 8),
                body.toString().substring(0, 8), refs.size(), mode.id(), input.id(),
                output, channel1, channel2, channelName + "/" + ccName,
                fmt(frx), fmt(fry), fmt(frz), fmt(ftx), fmt(fty), fmt(ftz),
                fmt(rx), fmt(ry), fmt(rz), fmt(tx), fmt(ty), fmt(tz),
                fmt(sx), fmt(sy), fmt(sz));
        editing = false;
        editingId = null;
        ModelUi.clearTreeSelection();
        body = null;
        selected.clear();
        expanded.clear();
        groups = null;
        groupSource = null;
        ModelMode.setTool(ModelTools.NONE);
        ModelMode.clearPicks();
        ModelUi.forceRefreshLeft();
    }

    /** 左栏重建指纹（只放“会改变左栏结构”的东西；数值在 Prop 里）。 */
    public static String signature() {
        return "anim:" + editing + ':' + editingId + ':' + body + ':' + invalid + ':'
                + mode.id() + ':' + input.id() + ':' + output + ':' + pendingAxis
                + ':' + expanded.hashCode();
    }

    // ================================================================
    // 左栏
    // ================================================================

    public static void buildLeft(final Container body) {
        body.add(new Label(Component.translatable(
                editingId == null ? "model.anim.new" : "model.anim.edit")).shadow(true));
        if (invalid) {
            body.add(new Label(Component.translatable("model.anim.invalid")).color(0xFFFF5555));
            body.add(new Label(Component.translatable("model.anim.repick")).color(0xFFFFAA55));
        }
        body.add(new Separator());

        // CC 外设注册名：脚本里用这个字符串查找动画
        body.add(new Label(Component.translatable("model.anim.cc_name")).color(0xFF8FA0D8));
        final com.ovo.sablestopnow.client.gui.lib.TextField ccNameField =
                new com.ovo.sablestopnow.client.gui.lib.TextField().bind(P_CCNAME);
        ccNameField.maxLength(64);
        ccNameField.placeholder("model.anim.cc_name_hint");
        ccNameField.command("anim.ccName");
        ccNameField.commit(value -> ccName = value == null ? "" : value.trim());
        body.add(ccNameField);

        // 模式
        body.add(new Label(Component.translatable("model.anim.mode")).color(0xFF8FA0D8));
        final Container modes = new Container();
        modes.layout = Layouts.hbox(0, 3);
        modes.prefH = 13;
        for (final AnimationMode m : AnimationMode.values()) {
            final Button button = new Button(Component.translatable("model.anim.mode." + m.id()),
                    () -> {
                        mode = m;
                        invalid = false;
                        ModelUi.forceRefreshLeft();
                    });
            button.prefW = Widget.FILL;
            button.toggled = mode == m;
            modes.add(button);
        }
        body.add(modes);
        if (mode == AnimationMode.CC) {
            body.add(new Label(Component.translatable("model.anim.cc_hint"))
                    .color(0xFFFFCC55));
        }

        // 输入
        body.add(new Label(Component.translatable("model.anim.input")).color(0xFF8FA0D8));
        final Container inputs = new Container();
        inputs.layout = Layouts.hbox(0, 3);
        inputs.prefH = 13;
        for (final AnimationInput in : AnimationInput.values()) {
            final Button button = new Button(Component.translatable("model.anim.input." + in.id()),
                    () -> {
                        input = in;
                        ModelUi.forceRefreshLeft();
                    });
            button.prefW = Widget.FILL;
            button.toggled = input == in;
            inputs.add(button);
        }
        body.add(inputs);
        if (input == AnimationInput.MANUAL) {
            final Checkbox out = new Checkbox(() -> output, v -> {
                output = v;
            }, () -> Component.translatable("model.anim.output"));
            out.switchStyle();
            body.add(out);
        }

        // Create 无线红石频道：输入或（手动+输出）时显示；一对物品 = 一个频率
        if (input == AnimationInput.LINK || (input == AnimationInput.MANUAL && output)) {
            body.add(new Label(Component.translatable("model.anim.channel")).color(0xFF8FA0D8));
            addChannel(body, "model.anim.channel.slot1", P_CH1, "anim.ch1", v -> channel1 = v);
            addChannel(body, "model.anim.channel.slot2", P_CH2, "anim.ch2", v -> channel2 = v);
            body.add(new Label(Component.translatable("model.anim.channel.name"))
                    .color(0xFF8FA0D8));
            final com.ovo.sablestopnow.client.gui.lib.TextField name =
                    new com.ovo.sablestopnow.client.gui.lib.TextField().bind(P_CHNAME);
            name.placeholder("model.anim.channel.name_hint");
            name.command("anim.chName");
            name.commit(text -> channelName = text.trim());
            body.add(name);
        }

        body.add(new Separator());
        // 模型组
        body.add(new Label(Component.translatable("model.anim.groups")).color(0xFF8FA0D8));
        ensureGroups();
        if (groups == null || groups.componentCount() == 0) {
            body.add(new Label(Component.translatable("model.anim.no_groups")).color(0xFFFFCC55));
        } else {
            body.add(new Label(() -> Component.translatable("model.anim.groups_picked",
                    selectedComponents().size())).color(0xFFB9C0EE));
            for (int i = 0; i < groups.componentCount(); i++) {
                final ModelGroups.Component c = groups.components().get(i);
                final long fp = c.fingerprint();
                final Container row = new Container();
                row.layout = Layouts.hbox(0, 2);
                row.prefH = 12;
                final Checkbox box = new Checkbox(
                        () -> selected.contains(fp),
                        v -> {
                            if (v) {
                                selected.add(fp);
                            } else {
                                selected.remove(fp);
                            }
                            recomputePivot();
                        },
                        () -> Component.translatable("model.anim.group_label",
                                selectedIndex(c), c.tris()));
                box.prefW = Widget.FILL;
                row.add(box);
                final Button expand = new Button(
                        Component.literal(expanded.contains(fp) ? "−" : "+"), () -> {
                    if (!expanded.remove(fp)) {
                        expanded.add(fp);
                    }
                    ModelUi.forceRefreshLeft();
                });
                expand.prefW = 14;
                row.add(expand);
                body.add(row);
                if (expanded.contains(fp)) {
                    for (final String name : featureNames(c.featureIds())) {
                        body.add(new Label(Component.literal("  · " + name)).color(0xFF9FB0E8));
                    }
                }
            }
            final Button recal = new Button(Component.translatable("model.anim.groups_recompute"),
                    () -> {
                        groupSource = null;
                        ensureGroups();
                        ModelUi.forceRefreshLeft();
                    });
            recal.prefW = Widget.FILL;
            body.add(recal);
        }

        body.add(new Separator());
        // 状态2
        body.add(new Label(Component.translatable("model.anim.state2")).color(0xFF8FA0D8));
        body.add(new Label(() -> Component.translatable("model.anim.pivot",
                fmt(pivotX), fmt(pivotY), fmt(pivotZ))).color(0xFFB9C0EE));
        final Button center = new Button(Component.translatable("model.anim.pivot_center"), () -> {
            pivotAuto = true;
            recomputePivot();
            ModelUi.forceRefreshLeft();
        });
        center.prefW = Widget.FILL;
        body.add(center);

        body.add(new Label(Component.translatable("model.anim.frame")).color(0xFFFFCC55));
        addNumber(body, "model.anim.frame_rot_x", CMD_FRX, P_FRX, -3600, 3600, 15, v -> frx = v);
        addNumber(body, "model.anim.frame_rot_y", CMD_FRY, P_FRY, -3600, 3600, 15, v -> fry = v);
        addNumber(body, "model.anim.frame_rot_z", CMD_FRZ, P_FRZ, -3600, 3600, 15, v -> frz = v);
        addNumber(body, "model.anim.frame_move_x", CMD_FTX, P_FTX, -64, 64, 0.125, v -> ftx = v);
        addNumber(body, "model.anim.frame_move_y", CMD_FTY, P_FTY, -64, 64, 0.125, v -> fty = v);
        addNumber(body, "model.anim.frame_move_z", CMD_FTZ, P_FTZ, -64, 64, 0.125, v -> ftz = v);

        final Container axes = new Container();
        axes.layout = Layouts.hbox(0, 3);
        axes.prefH = 13;
        final String[] axisNames = {"X", "Y", "Z"};
        for (int a = 0; a < 3; a++) {
            final int axis = a;
            final Button button = new Button(Component.literal(axisNames[a]), () -> {
                pendingAxis = axis;
                ModelMode.prompt("model.anim.pick_axis_face");
                ModelUi.forceRefreshLeft();
            });
            button.prefW = Widget.FILL;
            button.toggled = pendingAxis == axis;
            axes.add(button);
        }
        body.add(axes);
        if (pendingAxis >= 0) {
            body.add(new Label(Component.translatable("model.anim.pick_axis_face")).color(0xFFFFCC55));
        }

        body.add(new Label(Component.translatable("model.anim.object")).color(0xFF8FA0D8));
        addNumber(body, "model.anim.rot_x", CMD_RX, P_RX, -3600, 3600, 15, v -> rx = v);
        addNumber(body, "model.anim.rot_y", CMD_RY, P_RY, -3600, 3600, 15, v -> ry = v);
        addNumber(body, "model.anim.rot_z", CMD_RZ, P_RZ, -3600, 3600, 15, v -> rz = v);
        addNumber(body, "model.anim.move_x", CMD_TX, P_TX, -64, 64, 0.125, v -> tx = v);
        addNumber(body, "model.anim.move_y", CMD_TY, P_TY, -64, 64, 0.125, v -> ty = v);
        addNumber(body, "model.anim.move_z", CMD_TZ, P_TZ, -64, 64, 0.125, v -> tz = v);
        addNumber(body, "model.anim.scale_x", CMD_SX, P_SX, -8, 8, 0.125, v -> sx = v);
        addNumber(body, "model.anim.scale_y", CMD_SY, P_SY, -8, 8, 0.125, v -> sy = v);
        addNumber(body, "model.anim.scale_z", CMD_SZ, P_SZ, -8, 8, 0.125, v -> sz = v);

        body.add(new Separator());
        body.add(new Label(Component.translatable("model.anim.timing")).color(0xFF8FA0D8));
        addNumber(body, "model.anim.time12", CMD_T12, P_T12, 0, 60, 0.05, v -> time12 = v);
        addNumber(body, "model.anim.time21", CMD_T21, P_T21, 0, 60, 0.05, v -> time21 = v);

        body.add(new Separator());
        body.add(new Label(Component.translatable("model.anim.curve")).color(0xFF8FA0D8));
        addNumber(body, "model.anim.curve.x1", CMD_BX1, P_BX1, 0, 1, 0.01, v -> bx1 = v);
        addNumber(body, "model.anim.curve.y1", CMD_BY1, P_BY1, -2, 3, 0.01, v -> by1 = v);
        addNumber(body, "model.anim.curve.x2", CMD_BX2, P_BX2, 0, 1, 0.01, v -> bx2 = v);
        addNumber(body, "model.anim.curve.y2", CMD_BY2, P_BY2, -2, 3, 0.01, v -> by2 = v);
        final com.ovo.sablestopnow.client.gui.lib.BezierEditor curveEditor =
                new com.ovo.sablestopnow.client.gui.lib.BezierEditor(P_BX1, P_BY1, P_BX2, P_BY2);
        curveEditor.onChanged = () -> {
            bx1 = P_BX1.get();
            by1 = P_BY1.get();
            bx2 = P_BX2.get();
            by2 = P_BY2.get();
        };
        body.add(curveEditor);
        body.add(new Label(Component.translatable("model.anim.curve_hint")).color(0xFF9FB0E8));

        body.add(new Separator());
        body.add(new Label(Component.translatable("model.anim.preview")).color(0xFF8FA0D8));
        final Slider slider = new Slider(P_PREVIEW, 0.0, 1.0, 0.01);
        slider.prefW = Widget.FILL;
        slider.onPreview = v -> previewT = v;
        slider.onCommit = v -> previewT = v;
        body.add(slider);
        body.add(new Label(() -> Component.translatable("model.anim.finish_hint"))
                .color(0xFF8FA0D8));
    }

    private static void addChannel(final Container body, final String labelKey,
                                   final Prop<String> prop, final String command,
                                   final Consumer<String> setter) {
        body.add(new Label(Component.translatable(labelKey)).color(0xFF8FA0D8));
        Cmd.declare(command);
        final com.ovo.sablestopnow.client.gui.lib.ComboBox box =
                new com.ovo.sablestopnow.client.gui.lib.ComboBox(Widget.FILL, prop);
        box.suggestionSource(() -> com.ovo.sablestopnow.anim.AnimationLink.itemSuggestions());
        box.command(command);
        box.onCommit(text -> setter.accept(text == null ? "" : text.trim()));
        body.add(box);
    }

    private static void addNumber(final Container body, final String labelKey, final String command,
                                  final Prop<Double> prop, final double min, final double max,
                                  final double step, final Consumer<Double> setter) {
        Cmd.declare(command);
        final UiField field = UiField.number(labelKey, command, prop, min, max, step);
        field.format(v -> String.format(Locale.ROOT, "%.3f", v));
        field.commit(setter);
        body.add(field);
    }

    // ================================================================
    // 模型视图拾取
    // ================================================================

    /** 左键点了模型（hit 可能为 null = 空白）。 */
    public static void onModelClick(@Nullable final FeatureHover.Hit hit) {
        if (!editing) {
            return;
        }
        if (hit == null) {
            if (pendingAxis >= 0) {
                ModelMode.prompt("model.anim.pick_axis_face");
            }
            return;
        }
        // P3：owner 是零件定义 id。世界内命中的 hit.body() 是物理结构 id，
        // 必须用 hit.partId()（定义 id）比较；零件空间两者同为定义 id。
        final UUID hitOwner = hit.partId() != null ? hit.partId() : hit.body();
        if (body != null && hitOwner != null && !body.equals(hitOwner)) {
            return;
        }
        if (pendingAxis >= 0) {
            if (hit.kind() != FeatureHover.Kind.FACE || hit.face() == null) {
                ModelMode.prompt("model.anim.pick_axis_face");
                return;
            }
            final int axis = pendingAxis;
            final Vector3d n = hit.localNormal();
            final double[] aligned = AnimationMath.alignAxis(AnimationMath.IDENTITY_FRAME,
                    axis, n.x, n.y, n.z, false);
            // 对齐结果折算成编辑器里的坐标系欧拉角；否则输入框永远停在 0，
            // 用户看不到“点面对齐”到底把坐标系转到了哪。
            final double[] angles = AnimationMath.eulerDegrees(aligned);
            frx = angles[0];
            fry = angles[1];
            frz = angles[2];
            frame = AnimationMath.IDENTITY_FRAME.clone();
            pendingAxis = -1;
            invalid = false;
            pushProps();
            com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                    "[anim] align axis={} euler=({},{},{}) normal=({},{},{})", axis,
                    fmt(frx), fmt(fry), fmt(frz), fmt(n.x), fmt(n.y), fmt(n.z));
            ModelUi.forceRefreshLeft();
            return;
        }
        // 点模型面 = 勾选/取消该面所在的组
        if (body == null || groups == null) {
            return;
        }
        final Vector3d point = hit.localHit();
        final UUID solidId = hit.solidId();
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        for (final Solid.Placed placed : SolidClientState.placedOfPart(mc.level, body)) {
            if (!placed.solid().id().equals(solidId)) {
                continue;
            }
            final int component = groups.componentOfPoint(placed, point);
            if (component >= 0 && component < groups.componentCount()) {
                final long fp = groups.components().get(component).fingerprint();
                if (!selected.remove(fp)) {
                    selected.add(fp);
                }
                recomputePivot();
                return;
            }
        }
    }

    // ================================================================
    // 渲染预览
    // ================================================================

    /** 模型视图里，编辑中的组按预览 t 渲染；其它情况返回 null（状态1）。 */
    @Nullable
    public static Matrix4d previewMatrix(final UUID bodyId, final int componentId) {
        if (!editing || body == null || !body.equals(bodyId) || groups == null
                || componentId < 0 || componentId >= groups.componentCount()) {
            return null;
        }
        final ModelGroups.Component component = groups.components().get(componentId);
        if (!selected.contains(component.fingerprint()) || previewT <= 1.0e-6) {
            return null;
        }
        return matrix();
    }

    /** 状态2（t=1）的线框幽灵矩阵；只对选中的组返回。 */
    @Nullable
    public static Matrix4d state2Matrix(final UUID bodyId, final int componentId) {
        if (!editing || body == null || !body.equals(bodyId) || groups == null
                || componentId < 0 || componentId >= groups.componentCount()) {
            return null;
        }
        if (!selected.contains(groups.components().get(componentId).fingerprint())) {
            return null;
        }
        return buildMatrix(1.0);
    }

    @Nullable
    public static UUID editedBody() {
        return editing ? body : null;
    }

    public static double[] pivot() {
        return new double[] {pivotX, pivotY, pivotZ};
    }

    public static double[] frame() {
        return frame.clone();
    }

    private static double previewEased() {
        return AnimationMath.bezierEase(previewT, bx1, by1, bx2, by2);
    }

    /** gizmo 当前应显示的坐标系朝向（坐标系是静态参照，不随预览变化）。 */
    public static double[] gizmoFrame() {
        return AnimationMath.frameWithRotation(frame, frx, fry, frz, 1.0);
    }

    /** gizmo 原点：枢轴 + 坐标系平移（静态，不随预览变化）。 */
    public static double[] gizmoOrigin() {
        return new double[] {pivotX + ftx, pivotY + fty, pivotZ + ftz};
    }

    /** 预览进度（0=状态1，1=状态2）。 */
    public static double previewT() {
        return previewT;
    }

    public static int componentOfEdge(final Solid.Placed placed, final int edgeIndex) {
        return groups == null ? -1 : groups.componentOfEdge(placed, edgeIndex);
    }

    /** 该模型组是否被勾选（渲染高亮用；越界/未建图返回 false）。 */
    public static boolean isComponentSelected(final int componentId) {
        if (groups == null || componentId < 0 || componentId >= groups.componentCount()) {
            return false;
        }
        return selected.contains(groups.components().get(componentId).fingerprint());
    }

    public static int componentOfPoint(final Solid.Placed placed, final Vector3d point) {
        return groups == null ? -1 : groups.componentOfPoint(placed, point);
    }

    private static Matrix4d matrix() {
        // 预览滑块给的是**时间进度 u**；真正驱动姿态的是曲线后的 t。
        // 过冲曲线会在 u=1 前把 t 推过 1，这部分不能在预览里被抹掉。
        return buildMatrix(previewEased());
    }

    /**
     * 状态2 姿态：坐标系只作为参照系（旋转/平移进 F 与枢轴），
     * 局部旋转/平移为 0 时物体不会被坐标系自身推走。
     */
    private static Matrix4d buildMatrix(final double u) {
        // 坐标系是静态参照系：朝向/原点不随 u 插值；局部变换才插值。
        final double[] fEff = AnimationMath.frameWithRotation(frame, frx, fry, frz, 1.0);
        return AnimationMath.stateMatrix(pivotX + ftx, pivotY + fty, pivotZ + ftz,
                fEff,
                rx, ry, rz, tx, ty, tz, sx, sy, sz, u);
    }

    // ================================================================
    // 工具
    // ================================================================

    private static void ensureGroups() {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || body == null) {
            groups = null;
            groupSource = null;
            return;
        }
        // P3：body 字段是零件定义 id；分组始终在定义局部系计算。
        final List<Solid.Placed> source = SolidClientState.placedOfPart(mc.level, body);
        if (source != groupSource) {
            groupSource = source;
            groups = ModelGroups.cached(source);
            if (pivotAuto) {
                recomputePivot();
            }
        }
    }

    private static List<Integer> selectedComponents() {
        final List<Integer> out = new ArrayList<>();
        if (groups == null) {
            return out;
        }
        for (int i = 0; i < groups.componentCount(); i++) {
            if (selected.contains(groups.components().get(i).fingerprint())) {
                out.add(i);
            }
        }
        out.sort(Comparator.naturalOrder());
        return out;
    }

    private static void recomputePivot() {
        if (groups == null) {
            return;
        }
        final List<Integer> ids = selectedComponents();
        if (ids.isEmpty()) {
            return;
        }
        final double[] pivot = groups.pivotOf(ids.stream().mapToInt(Integer::intValue).toArray());
        pivotX = pivot[0];
        pivotY = pivot[1];
        pivotZ = pivot[2];
    }

    private static int selectedIndex(final ModelGroups.Component component) {
        if (groups == null) {
            return 0;
        }
        return groups.components().indexOf(component) + 1;
    }

    private static List<String> featureNames(final List<UUID> ids) {
        final List<String> out = new ArrayList<>();
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || ids == null) {
            return out;
        }
        for (final UUID id : ids) {
            final Solid solid = SolidClientState.byId(mc.level, id);
            if (solid != null) {
                out.add(FeatureNames.of(solid));
            }
        }
        return out;
    }

    private static void normalizeFrameAngles() {
        final org.joml.Matrix3d total = AnimationMath.rotation(frx, fry, frz);
        total.mul(AnimationMath.frameMatrix(frame));
        final double[] angles = AnimationMath.eulerDegrees(AnimationMath.frameOf(total));
        frx = angles[0];
        fry = angles[1];
        frz = angles[2];
        frame = AnimationMath.IDENTITY_FRAME.clone();
    }

    private static void pushProps() {
        P_RX.set(rx);
        P_RY.set(ry);
        P_RZ.set(rz);
        P_FRX.set(frx);
        P_FRY.set(fry);
        P_FRZ.set(frz);
        P_FTX.set(ftx);
        P_FTY.set(fty);
        P_FTZ.set(ftz);
        P_TX.set(tx);
        P_TY.set(ty);
        P_TZ.set(tz);
        P_SX.set(sx);
        P_SY.set(sy);
        P_SZ.set(sz);
        P_T12.set(time12);
        P_T21.set(time21);
        P_BX1.set(bx1);
        P_BY1.set(by1);
        P_BX2.set(bx2);
        P_BY2.set(by2);
        P_PREVIEW.set(previewT);
        P_CH1.set(channel1);
        P_CH2.set(channel2);
        P_CHNAME.set(channelName);
        P_CCNAME.set(ccName);
    }

    /** 下一个自动编号（与服务端 nextNameNo 规则一致）。 */
    private static int nextNameNo(final UUID bodyId) {
        int max = 0;
        if (bodyId == null) {
            return 1;
        }
        for (final Animation animation : AnimationClientState.ofBody(bodyId)) {
            max = Math.max(max, animation.nameNo());
        }
        return max + 1;
    }

    private static String fmt(final double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }
}
