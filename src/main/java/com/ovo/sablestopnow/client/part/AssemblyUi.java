package com.ovo.sablestopnow.client.part;

import com.ovo.sablestopnow.client.gui.lib.Button;
import com.ovo.sablestopnow.client.gui.lib.Checkbox;
import com.ovo.sablestopnow.client.gui.lib.Container;
import com.ovo.sablestopnow.client.gui.lib.Label;
import com.ovo.sablestopnow.client.gui.lib.Separator;
import com.ovo.sablestopnow.client.gui.lib.TextField;
import com.ovo.sablestopnow.client.gui.lib.Widget;
import com.ovo.sablestopnow.client.model.ModelMode;
import com.ovo.sablestopnow.client.model.ModelUi;
import com.ovo.sablestopnow.part.PartClientState;
import com.ovo.sablestopnow.part.PartDefinition;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.part.PartInstanceData;
import com.ovo.sablestopnow.part.PartNetworking;
import com.ovo.sablestopnow.part.PartOperation;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * 装配体 tab（P4）：零件级克隆/阵列/镜像、关联实例、实例属性、使独立/复制独立定义。
 *
 * <p>P5 的新配合 UI 也会挂在这个 tab；这里只实现 P4 的静态装配操作。
 */
public final class AssemblyUi {

    /** 装配体 tab 上边栏功能入口（点击 tab 时不自动展开任何一项）。 */
    public enum Function { NONE, MATES, INSTANCES, CLONE, PATTERN, MIRROR }

    private static Function function = Function.NONE;
    private static int functionPage;

    private static final Set<UUID> SELECTED_SOURCES = new LinkedHashSet<>();
    private static String lastStatus = "";
    private static boolean lastStatusError;

    @Nullable
    private static UUID editingOperationId;

    // 操作参数草稿（字符串，按钮点击时解析；解析失败回退默认值）。
    private static String cloneTx = "2";
    private static String cloneTy = "0";
    private static String cloneTz = "0";
    private static String cloneRx = "0";
    private static String cloneRy = "0";
    private static String cloneRz = "0";

    private static String patD1x = "1";
    private static String patD1y = "0";
    private static String patD1z = "0";
    private static String patN1 = "2";
    private static String patS1 = "2";
    private static String patD2x = "0";
    private static String patD2y = "0";
    private static String patD2z = "1";
    private static String patN2 = "1";
    private static String patS2 = "2";

    private static String mirrorAxis = "X";
    private static String mirrorOffset = "1";
    /** 从视图选取的镜像参考平面（体/结构局部坐标）；为空时用轴+偏移。 */
    @Nullable
    private static org.joml.Vector3d mirrorPickedOrigin;
    @Nullable
    private static org.joml.Vector3d mirrorPickedNormal;

    /** 世界参考拾取模式：镜像面 / 阵列方向1 / 阵列方向2。 */
    private enum RefPick { NONE, MIRROR_PLANE, PATTERN_DIR1, PATTERN_DIR2 }

    private static RefPick refPick = RefPick.NONE;

    private static String propNameDraft = "";
    private static String propNameServer = "";
    @Nullable
    private static UUID propNameFor;
    @Nullable
    private static UUID inspectedInstance;

    private AssemblyUi() {
    }

    public static void setStatus(final String key, final boolean error) {
        lastStatus = key;
        lastStatusError = error;
    }

    public static void selectFunction(@Nullable final Function next) {
        final Function target = next == null ? Function.NONE : next;
        refPick = RefPick.NONE;
        if (target != Function.MATES && (AssemblyMateUi.active() || AssemblyMateUi.awaitingBody())) {
            AssemblyMateUi.resetSilent();
            if (com.ovo.sablestopnow.client.model.ModelTools.MATE_PICK.equals(ModelMode.tool())) {
                ModelMode.setTool(com.ovo.sablestopnow.client.model.ModelTools.NONE);
            }
        }
        function = target;
        if (target == Function.MATES) {
            // 用户反馈 #8：点配合先进入“选元素”状态，选完两端后再在左栏选可用类型。
            AssemblyMateUi.begin();
        } else if (!com.ovo.sablestopnow.client.part.PartPlacement.active()) {
            // 克隆/阵列/镜像要在 3D 视图点选源实例：确保当前没有别的模型工具拦截左键。
            if (!com.ovo.sablestopnow.client.model.ModelTools.NONE.equals(ModelMode.tool())) {
                ModelMode.setTool(com.ovo.sablestopnow.client.model.ModelTools.NONE);
                ModelMode.clearPicks();
            }
        }
        ModelUi.showLeftPanel();
        ModelUi.forceRefreshTop();
        ModelUi.forceRefreshLeft();
    }

    public static void resetFunction() {
        function = Function.NONE;
    }

    /** 取消/关闭功能界面：清空当前功能草稿，回到左栏基本页面。 */
    public static void cancelPanel() {
        function = Function.NONE;
        editingOperationId = null;
        SELECTED_SOURCES.clear();
        inspectedInstance = null;
        lastStatus = "";
        refPick = RefPick.NONE;
        mirrorPickedOrigin = null;
        mirrorPickedNormal = null;
        if (AssemblyMateUi.active() || AssemblyMateUi.awaitingBody()) {
            AssemblyMateUi.resetSilent();
        }
        if (com.ovo.sablestopnow.client.model.ModelTools.MATE_PICK.equals(ModelMode.tool())) {
            ModelMode.setTool(com.ovo.sablestopnow.client.model.ModelTools.NONE);
        }
    }

    /** 保存后关闭功能界面：回到左栏基本页面（保留选中结构）。 */
    public static void finishPanel() {
        function = Function.NONE;
        editingOperationId = null;
        lastStatus = "";
        refPick = RefPick.NONE;
        mirrorPickedOrigin = null;
        mirrorPickedNormal = null;
        if (AssemblyMateUi.active() || AssemblyMateUi.awaitingBody()) {
            AssemblyMateUi.resetSilent();
        }
        if (com.ovo.sablestopnow.client.model.ModelTools.MATE_PICK.equals(ModelMode.tool())) {
            ModelMode.setTool(com.ovo.sablestopnow.client.model.ModelTools.NONE);
        }
    }

    /**
     * 左栏底部“完成”：保存当前装配体操作并关闭左栏。
     * 返回 true 表示保存成功或没有待保存内容，可以关闭。
     */
    public static boolean commit() {
        if (function == Function.MATES) {
            return !AssemblyMateUi.active() || AssemblyMateUi.apply();
        }
        if (editingOperationId != null) {
            final Minecraft mc = Minecraft.getInstance();
            final ResourceLocation dim = mc == null || mc.level == null
                    ? null : mc.level.dimension().location();
            final PartInstanceData data = dim == null ? null : PartClientState.instanceData(dim);
            final PartOperation op = data == null ? null : data.operations().get(editingOperationId);
            if (op != null) {
                PartNetworking.sendInstanceAction("update_operation", op.id(), null, "",
                        paramsFor(op.kind()));
                setStatus("part.assembly.updated", false);
            }
            editingOperationId = null;
            return true;
        }
        if (function == Function.CLONE || function == Function.PATTERN
                || function == Function.MIRROR) {
            return createOperation(function == Function.CLONE ? PartOperation.Kind.CLONE
                    : function == Function.PATTERN ? PartOperation.Kind.PATTERN
                    : PartOperation.Kind.MIRROR);
        }
        return true;
    }

    public static Function function() {
        return function;
    }

    /** 仅供其它入口把左栏切到“配合”面板（不发刷新，由调用方统一刷新）。 */
    public static void openMates() {
        function = Function.MATES;
    }

    private static Function functionForKind(final PartOperation.Kind kind) {
        return switch (kind) {
            case CLONE -> Function.CLONE;
            case PATTERN -> Function.PATTERN;
            case MIRROR -> Function.MIRROR;
        };
    }

    /** 实例右键菜单入口：把该实例设为源并切到装配体 tab（参数可在左栏继续调整）。 */
    public static void prepareFromInstance(final PartInstance inst, final PartOperation.Kind kind) {
        if (inst == null || kind == null) {
            return;
        }
        SELECTED_SOURCES.clear();
        if (inst.driver() != null) {
            setStatus("part.assembly.linked_source_blocked", true);
        } else {
            SELECTED_SOURCES.add(inst.id());
            inspectedInstance = inst.id();
            editingOperationId = null;
            resetDefaults(kind);
            setStatus("part.assembly.prefilled", false);
            function = functionForKind(kind);
        }
        if (!com.ovo.sablestopnow.client.part.PartPlacement.active()
                && !com.ovo.sablestopnow.client.model.ModelTools.NONE.equals(ModelMode.tool())) {
            ModelMode.setTool(com.ovo.sablestopnow.client.model.ModelTools.NONE);
            ModelMode.clearPicks();
        }
        ModelUi.switchTab(com.ovo.sablestopnow.client.model.ModelTools.TAB_ASSEMBLY);
        ModelUi.showLeftPanel();
        ModelUi.forceRefreshLeft();
    }

    private static void resetDefaults(final PartOperation.Kind kind) {
        switch (kind) {
            case CLONE -> {
                cloneTx = "2";
                cloneTy = "0";
                cloneTz = "0";
                cloneRx = "0";
                cloneRy = "0";
                cloneRz = "0";
            }
            case PATTERN -> {
                patD1x = "1";
                patD1y = "0";
                patD1z = "0";
                patN1 = "2";
                patS1 = "2";
                patD2x = "0";
                patD2y = "0";
                patD2z = "1";
                patN2 = "1";
                patS2 = "2";
            }
            case MIRROR -> {
                mirrorAxis = "X";
                // 默认偏移 1 格（平面经过源组中心 + 1）：镜像副本不会与源重叠，
                // 用户能立刻看到镜像生效；需要原地面镜像时可改为 0。
                mirrorOffset = "1";
                mirrorPickedOrigin = null;
                mirrorPickedNormal = null;
            }
        }
        refPick = RefPick.NONE;
    }

    public static void buildTop(final Container row) {
        // 与模型 tab 特征键完全同款：36x44 竖向键、上动图下文字、< > 翻页。
        final com.ovo.sablestopnow.client.gui.lib.PagedRow pager =
                new com.ovo.sablestopnow.client.gui.lib.PagedRow(36, 44, 3, 14);
        pager.page(functionPage);
        pager.onPageChanged(p -> functionPage = p);
        pager.addItem(ModelUi.animatedFunctionButton("part.assembly.fn.mates", "function/mate.png",
                () -> selectFunction(Function.MATES), "part.mate.filter_hint",
                function == Function.MATES));
        pager.addItem(ModelUi.animatedFunctionButton("part.assembly.fn.instances", "function/instance_props.png",
                () -> selectFunction(Function.INSTANCES), "part.assembly.fn.instances.hint",
                function == Function.INSTANCES));
        pager.addItem(ModelUi.animatedFunctionButton("part.assembly.fn.clone", "feature/clone.png",
                () -> selectFunction(Function.CLONE), "part.assembly.fn.clone.hint",
                function == Function.CLONE));
        pager.addItem(ModelUi.animatedFunctionButton("part.assembly.fn.pattern", "feature/pattern.png",
                () -> selectFunction(Function.PATTERN), "part.assembly.fn.pattern.hint",
                function == Function.PATTERN));
        pager.addItem(ModelUi.animatedFunctionButton("part.assembly.fn.mirror", "feature/mirror.png",
                () -> selectFunction(Function.MIRROR), "part.assembly.fn.mirror.hint",
                function == Function.MIRROR));
        row.add(pager);
        // 容器高度必须覆盖 44px 按钮，否则父容器命中只在上 15px（只有图标区可点）。
        row.prefH = 44;
    }

    public static void buildLeft(final Container body) {
        final Minecraft mc = Minecraft.getInstance();
        final Level level = mc == null ? null : mc.level;
        final UUID bodyId = ModelMode.selectedModel();
        body.add(new Label(Component.translatable("part.assembly.title")).shadow(true));
        if (level == null || bodyId == null) {
            body.add(new Label(Component.translatable("part.assembly.no_body"))
                    .color(0xFFFFCC55));
            return;
        }
        final ResourceLocation dim = level.dimension().location();
        final List<PartInstance> instances = PartClientState.instancesOfBody(dim, bodyId);
        // 清理已经不存在的源选择。
        final Set<UUID> alive = new LinkedHashSet<>();
        for (final PartInstance inst : instances) {
            alive.add(inst.id());
        }
        SELECTED_SOURCES.retainAll(alive);
        if (inspectedInstance != null && !alive.contains(inspectedInstance)) {
            inspectedInstance = null;
        }
        body.add(new Label(Component.literal("body " + shortId(bodyId))).color(0xFF8FA0D8));
        body.add(new Separator());
        switch (function) {
            case MATES -> AssemblyMateUi.buildLeft(body, bodyId);
            case INSTANCES -> {
                buildSourceList(body, instances);
                final PartInstance inspected = inspectedFor(instances);
                if (inspected != null) {
                    buildInstanceProperties(body, inspected);
                }
                body.add(new Separator());
                body.add(new Label(Component.translatable("part.assembly.ops")).color(0xFF8FA0D8));
                buildOperationsList(body, dim, bodyId);
            }
            case CLONE -> buildOperationPanel(body, instances, PartOperation.Kind.CLONE);
            case PATTERN -> buildOperationPanel(body, instances, PartOperation.Kind.PATTERN);
            case MIRROR -> buildOperationPanel(body, instances, PartOperation.Kind.MIRROR);
            case NONE -> {
                if (AssemblyMateUi.active()) {
                    AssemblyMateUi.buildLeft(body, bodyId);
                } else {
                    body.add(new Label(Component.translatable("part.assembly.left.choose_function"))
                            .color(0xFF8FA0D8).overflow(Label.Overflow.WRAP));
                }
            }
        }
        if (!lastStatus.isEmpty()) {
            body.add(new Label(Component.translatable(lastStatus))
                    .color(lastStatusError ? 0xFFFF6655 : 0xFF88DD99));
        }
    }

    /** 实例多选源列表（克隆/阵列/镜像和实例面板共用）。 */
    private static void buildSourceList(final Container body, final List<PartInstance> instances) {
        body.add(new Label(() -> Component.translatable("part.assembly.selected_count",
                SELECTED_SOURCES.size())).color(0xFFB9C0EE));
        body.add(new Label(Component.translatable("part.assembly.instances"))
                .color(0xFF8FA0D8));
        if (instances.isEmpty()) {
            body.add(new Label(Component.translatable("part.assembly.no_instances"))
                    .color(0xFF8FA0D8));
        }
        for (final PartInstance inst : instances) {
            final PartDefinition def = PartClientState.definition(inst.partId());
            final String defName = def == null ? shortId(inst.partId()) : def.name();
            final String suffix = inst.driver() == null ? "" : " ⇄";
            final Checkbox cb = new Checkbox(() -> SELECTED_SOURCES.contains(inst.id()),
                    on -> {
                        if (on) {
                            SELECTED_SOURCES.add(inst.id());
                            inspectedInstance = inst.id();
                        } else {
                            SELECTED_SOURCES.remove(inst.id());
                        }
                    },
                    () -> Component.literal(inst.name() + " #" + inst.instanceNo()
                            + " · " + defName + suffix));
            cb.enabled = inst.driver() == null;
            body.add(cb);
        }
    }

    /** 克隆/阵列/镜像各自的独立面板：源列表 + 单一操作参数 + 创建按钮。 */
    private static void buildOperationPanel(final Container body, final List<PartInstance> instances,
                                            final PartOperation.Kind kind) {
        buildSourceList(body, instances);
        body.add(new Label(Component.translatable("part.assembly.view_pick_hint"))
                .color(0xFFB9C0EE).overflow(Label.Overflow.WRAP));
        body.add(new Separator());
        buildOperationParams(body, kind);
    }

    /** 当前功能是否允许直接在 3D 视图里点选/取消源实例（克隆/阵列/镜像）。 */
    public static boolean isSourcePickActive() {
        return function == Function.CLONE || function == Function.PATTERN
                || function == Function.MIRROR;
    }

    public static Set<UUID> selectedSourceIds() {
        return Set.copyOf(SELECTED_SOURCES);
    }

    /** 3D 视图点击零件实例：切换它是否作为当前克隆/阵列/镜像的源。 */
    public static void toggleSourceFromView(final UUID instanceId) {
        if (!isSourcePickActive() || instanceId == null) {
            return;
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return;
        }
        final UUID bodyId = ModelMode.selectedModel();
        final PartInstance inst = PartClientState.instance(mc.level.dimension().location(),
                instanceId);
        if (inst == null) {
            return;
        }
        if (bodyId != null && !bodyId.equals(inst.bodyId())) {
            setStatus("part.assembly.source_other_body", true);
            ModelUi.forceRefreshLeft();
            return;
        }
        if (inst.driver() != null) {
            setStatus("part.assembly.linked_source_blocked", true);
            ModelUi.forceRefreshLeft();
            return;
        }
        if (!SELECTED_SOURCES.remove(instanceId)) {
            SELECTED_SOURCES.add(instanceId);
            inspectedInstance = instanceId;
            setStatus("part.assembly.source_added", false);
        } else {
            setStatus("part.assembly.source_removed", false);
        }
        ModelUi.forceRefreshLeft();
    }

    /** 已创建操作的编辑/更新/删除列表。 */
    private static void buildOperationsList(final Container body, final ResourceLocation dim,
                                            final UUID bodyId) {
        final PartInstanceData data = PartClientState.instanceData(dim);
        final List<PartOperation> operations = data == null ? List.of()
                : data.operationsOfBody(bodyId);
        if (editingOperationId != null) {
            final PartOperation op = data == null ? null : data.operations().get(editingOperationId);
            if (op == null) {
                editingOperationId = null;
            } else {
                body.add(new Label(Component.translatable("part.assembly.editing",
                        op.kind().name())).color(0xFFFFCC55));
                body.add(new Button(Component.translatable("part.assembly.update"), () -> {
                    final CompoundTag params = paramsFor(op.kind());
                    PartNetworking.sendInstanceAction("update_operation", op.id(), null, "", params);
                    setStatus("part.assembly.updated", false);
                    ModelUi.forceRefreshLeft();
                }).width(Widget.FILL));
                body.add(new Button(Component.translatable("part.assembly.cancel_edit"), () -> {
                    editingOperationId = null;
                    ModelUi.forceRefreshLeft();
                }).width(Widget.FILL));
            }
        }
        if (operations.isEmpty()) {
            body.add(new Label(Component.translatable("part.assembly.no_ops"))
                    .color(0xFF8FA0D8));
        }
        for (final PartOperation op : operations) {
            final String label = op.kind().name() + " · " + op.sourceInstanceIds().size()
                    + "→" + op.resultInstanceIds().size();
            body.add(new Button(Component.literal(label), () -> {
                editingOperationId = op.id();
                SELECTED_SOURCES.clear();
                SELECTED_SOURCES.addAll(op.sourceInstanceIds());
                prefillFrom(op);
                setStatus("part.assembly.edit_loaded", false);
                ModelUi.forceRefreshLeft();
            }).width(Widget.FILL));
            body.add(new Button(Component.translatable("part.assembly.delete_op"), () -> {
                PartNetworking.sendInstanceAction("delete_operation", op.id(), null, "",
                        new CompoundTag());
                if (op.id().equals(editingOperationId)) {
                    editingOperationId = null;
                }
                setStatus("part.assembly.deleted_op", false);
                ModelUi.forceRefreshLeft();
            }).width(Widget.FILL));
        }
    }

    @Nullable
    private static PartInstance inspectedFor(final List<PartInstance> instances) {
        final UUID active = ClientPartEditContext.activeInstance();
        if (active != null) {
            for (final PartInstance inst : instances) {
                if (inst.id().equals(active)) {
                    inspectedInstance = inst.id();
                    return inst;
                }
            }
        }
        if (inspectedInstance != null) {
            for (final PartInstance inst : instances) {
                if (inst.id().equals(inspectedInstance)) {
                    return inst;
                }
            }
        }
        for (final PartInstance inst : instances) {
            if (SELECTED_SOURCES.contains(inst.id())) {
                inspectedInstance = inst.id();
                return inst;
            }
        }
        return instances.isEmpty() ? null : instances.get(0);
    }

    private static void buildInstanceProperties(final Container body, final PartInstance inst) {
        body.add(new Separator());
        body.add(new Label(Component.translatable("part.assembly.props", inst.name(),
                "#" + inst.instanceNo())).color(0xFFCFD8FF));
        if (propNameFor == null || !propNameFor.equals(inst.id())
                || !propNameServer.equals(inst.name())) {
            propNameFor = inst.id();
            propNameServer = inst.name();
            propNameDraft = inst.name();
        }
        final TextField name = new TextField(propNameDraft);
        name.maxLength(64);
        name.placeholder("part.properties.name_placeholder");
        name.changed(v -> propNameDraft = v);
        body.add(name);
        body.add(new Button(Component.translatable("part.properties.rename"), () -> {
            final String value = propNameDraft == null ? "" : propNameDraft.trim();
            if (!value.isEmpty()) {
                final CompoundTag data = new CompoundTag();
                data.putString("name", value);
                PartNetworking.sendInstanceAction("set_props", inst.id(), null, "", data);
                setStatus("part.properties.renamed", false);
            }
            ModelUi.forceRefreshLeft();
        }).width(Widget.FILL));

        addFlag(body, inst, "visible", Component.translatable("part.properties.visible"));
        addFlag(body, inst, "translucent", Component.translatable("part.properties.translucent"));
        final Checkbox draggable = addFlag(body, inst, "draggable",
                Component.translatable("part.properties.draggable"));
        final Checkbox mate = addFlag(body, inst, "mateEnabled",
                Component.translatable("part.properties.mate_enabled"));
        if (inst.driver() != null) {
            draggable.enabled = false;
            mate.enabled = false;
            body.add(new Label(Component.translatable("part.properties.linked_hint"))
                    .color(0xFFFFCC55).overflow(Label.Overflow.WRAP));
            body.add(new Button(Component.translatable("part.properties.make_independent"), () -> {
                PartNetworking.sendInstanceAction("make_independent", inst.id(), null, "",
                        new CompoundTag());
                setStatus("part.properties.made_independent", false);
                ModelUi.forceRefreshLeft();
            }).width(Widget.FILL));
        }
        body.add(new Button(Component.translatable("part.properties.copy_definition"), () -> {
            PartNetworking.sendInstanceAction("copy_instance_definition", inst.id(),
                    UUID.randomUUID(), "", new CompoundTag());
            setStatus("part.properties.copy_requested", false);
            ModelUi.forceRefreshLeft();
        }).width(Widget.FILL));
        body.add(new Button(Component.translatable("part.properties.isolate"), () -> {
            PartNetworking.sendInstanceAction("isolate_instance", inst.id(), null, "",
                    new CompoundTag());
            setStatus("part.properties.isolated", false);
            ModelUi.forceRefreshLeft();
        }).width(Widget.FILL));
        body.add(new Button(Component.translatable("part.properties.delete"), () -> {
            PartNetworking.sendInstanceAction("delete_instance", inst.id(), null, "",
                    new CompoundTag());
            SELECTED_SOURCES.remove(inst.id());
            setStatus("part.properties.deleted", false);
            ModelUi.forceRefreshLeft();
        }).width(Widget.FILL));
    }

    private static Checkbox addFlag(final Container body, final PartInstance inst,
                                    final String field, final Component label) {
        final Checkbox cb = new Checkbox(() -> {
            final PartInstance live = liveInstance(inst.id());
            if (live == null) {
                return false;
            }
            return switch (field) {
                case "visible" -> live.visible();
                case "translucent" -> live.translucent();
                case "draggable" -> live.draggable();
                case "mateEnabled" -> live.mateEnabled();
                default -> false;
            };
        }, on -> {
            final CompoundTag data = new CompoundTag();
            data.putBoolean(field, on);
            PartNetworking.sendInstanceAction("set_props", inst.id(), null, "", data);
        }, () -> label);
        body.add(cb);
        return cb;
    }

    @Nullable
    private static PartInstance liveInstance(final UUID id) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null || id == null) {
            return null;
        }
        return PartClientState.instance(mc.level.dimension().location(), id);
    }

    /** 当前是否正在等待玩家在 3D 视图里点选参考物（镜像面 / 阵列方向）。 */
    public static boolean isReferencePickActive() {
        return refPick != RefPick.NONE
                && (function == Function.MIRROR || function == Function.PATTERN);
    }

    /** 取消参考物拾取模式（Esc / 切功能）。 */
    public static void cancelReferencePick() {
        if (refPick != RefPick.NONE) {
            refPick = RefPick.NONE;
            setStatus("part.assembly.ref_pick_cancelled", false);
            ModelUi.forceRefreshLeft();
        }
    }

    /**
     * 在世界里对当前源零件点选参考物：
     * 镜像 = 点平面/基准面作为镜像面；阵列 = 点棱/线作为方向。
     */
    public static boolean pickReferenceFromWorld(final Minecraft mc) {
        if (!isReferencePickActive() || mc == null || mc.level == null) {
            return false;
        }
        final UUID bodyId = ModelMode.selectedModel();
        if (bodyId == null) {
            setStatus("part.assembly.no_body", true);
            ModelUi.forceRefreshLeft();
            return true;
        }
        if (refPick == RefPick.MIRROR_PLANE) {
            // ① 基准面特征方片
            final com.ovo.sablestopnow.client.model.PlanePick.Hit ph =
                    com.ovo.sablestopnow.client.model.PlanePick.pickNow(mc);
            if (ph != null) {
                final PartInstance inst = liveInstance(ph.instanceId());
                if (inst != null && !inst.bodyId().equals(bodyId)) {
                    setStatus("part.assembly.source_other_body", true);
                    ModelUi.forceRefreshLeft();
                    return true;
                }
                org.joml.Vector3d origin = new org.joml.Vector3d(ph.localHit());
                org.joml.Vector3d normal = new org.joml.Vector3d(
                        ph.plane().nx(), ph.plane().ny(), ph.plane().nz()).normalize();
                if (inst != null) {
                    origin = inst.transform().apply(origin);
                    normal = inst.transform().applyNormal(normal).normalize();
                }
                if (origin != null && normal.lengthSquared() > 1.0e-12) {
                    mirrorPickedOrigin = origin;
                    mirrorPickedNormal = normal.normalize();
                    refPick = RefPick.NONE;
                    setStatus("part.assembly.ref_plane_set", false);
                    ModelUi.forceRefreshLeft();
                    return true;
                }
            }
            // ② 模型上的平面（面）
            com.ovo.sablestopnow.client.model.FeatureHover.update(mc);
            final com.ovo.sablestopnow.client.model.FeatureHover.Hit fh =
                    com.ovo.sablestopnow.client.model.FeatureHover.get();
            if (fh != null && fh.face() != null && fh.face().planar()
                    && fh.localNormal() != null) {
                final PartInstance inst = liveInstance(fh.instanceId());
                if (inst != null && !inst.bodyId().equals(bodyId)) {
                    setStatus("part.assembly.source_other_body", true);
                    ModelUi.forceRefreshLeft();
                    return true;
                }
                org.joml.Vector3d origin = new org.joml.Vector3d(
                        fh.localCenter() == null ? fh.localHit() : fh.localCenter());
                org.joml.Vector3d normal = new org.joml.Vector3d(fh.localNormal()).normalize();
                if (inst != null) {
                    origin = inst.transform().apply(origin);
                    normal = inst.transform().applyNormal(normal).normalize();
                }
                if (normal.lengthSquared() > 1.0e-12) {
                    mirrorPickedOrigin = origin;
                    mirrorPickedNormal = normal.normalize();
                    refPick = RefPick.NONE;
                    setStatus("part.assembly.ref_plane_set", false);
                    ModelUi.forceRefreshLeft();
                    return true;
                }
            }
            setStatus("part.assembly.ref_plane_miss", true);
            ModelUi.forceRefreshLeft();
            return true;
        }
        // 阵列方向：点线/棱（面兜底时取离命中点最近的棱）
        com.ovo.sablestopnow.client.model.FeatureHover.update(mc);
        final com.ovo.sablestopnow.client.model.FeatureHover.Hit fh =
                com.ovo.sablestopnow.client.model.FeatureHover.get();
        double[] seg = null;
        PartInstance inst = null;
        if (fh != null && fh.face() != null && !fh.face().segments().isEmpty()) {
            final java.util.List<double[]> segs = fh.face().segments();
            int idx = fh.index();
            if (fh.kind() != com.ovo.sablestopnow.client.model.FeatureHover.Kind.EDGE
                    || idx < 0 || idx >= segs.size()) {
                double best = Double.MAX_VALUE;
                idx = -1;
                final org.joml.Vector3d p = new org.joml.Vector3d(fh.localHit());
                for (int i = 0; i < segs.size(); i++) {
                    final double[] sg = segs.get(i);
                    final org.joml.Vector3d a = new org.joml.Vector3d(sg[0], sg[1], sg[2]);
                    final org.joml.Vector3d ab = new org.joml.Vector3d(
                            sg[3] - sg[0], sg[4] - sg[1], sg[5] - sg[2]);
                    final double len2 = ab.lengthSquared();
                    double t = len2 < 1.0e-12 ? 0.0 : new org.joml.Vector3d(p).sub(a).dot(ab) / len2;
                    t = Math.max(0.0, Math.min(1.0, t));
                    final double d = new org.joml.Vector3d(a).fma(t, ab).distance(p);
                    if (d < best) {
                        best = d;
                        idx = i;
                    }
                }
                if (best > 0.5) {
                    idx = -1;
                }
            }
            if (idx >= 0) {
                seg = segs.get(idx);
                inst = liveInstance(fh.instanceId());
            }
        }
        if (seg == null) {
            final com.ovo.sablestopnow.client.model.BoxPick.Hit bh =
                    com.ovo.sablestopnow.client.model.BoxPick.nearest(mc);
            if (bh != null) {
                final double[] loc = com.ovo.sablestopnow.client.model.BoxPick.toLocal(
                        mc.level, bh.body(), bh.instanceId(), bh.worldPoint(), bh.worldNormal());
                if (loc != null) {
                    seg = com.ovo.sablestopnow.client.model.BoxPick.nearestEdgeLocal(
                            bh.localBox(), new org.joml.Vector3d(loc[0], loc[1], loc[2]));
                }
                inst = liveInstance(bh.instanceId());
            }
        }
        if (seg == null) {
            setStatus("part.assembly.ref_dir_miss", true);
            ModelUi.forceRefreshLeft();
            return true;
        }
        if (inst != null && !inst.bodyId().equals(bodyId)) {
            setStatus("part.assembly.source_other_body", true);
            ModelUi.forceRefreshLeft();
            return true;
        }
        org.joml.Vector3d dir = new org.joml.Vector3d(
                seg[3] - seg[0], seg[4] - seg[1], seg[5] - seg[2]);
        if (dir.lengthSquared() < 1.0e-12) {
            setStatus("part.assembly.ref_dir_miss", true);
            ModelUi.forceRefreshLeft();
            return true;
        }
        dir.normalize();
        if (inst != null) {
            dir = inst.transform().applyDirection(dir).normalize();
        }
        final boolean second = refPick == RefPick.PATTERN_DIR2;
        if (second) {
            patD2x = fmt(dir.x);
            patD2y = fmt(dir.y);
            patD2z = fmt(dir.z);
        } else {
            patD1x = fmt(dir.x);
            patD1y = fmt(dir.y);
            patD1z = fmt(dir.z);
        }
        refPick = RefPick.NONE;
        setStatus("part.assembly.ref_dir_set", false);
        ModelUi.forceRefreshLeft();
        return true;
    }

    /** 当前选中源实例在结构局部系的质心（用于“轴 + 相对偏移”的镜像面与克隆旋转中心）。 */
    @Nullable
    private static org.joml.Vector3d sourceCentroid() {
        final Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return null;
        }
        final ResourceLocation dim = mc.level.dimension().location();
        final org.joml.Vector3d out = new org.joml.Vector3d();
        int n = 0;
        for (final UUID id : SELECTED_SOURCES) {
            final PartInstance inst = PartClientState.instance(dim, id);
            if (inst != null) {
                out.add(inst.transform().x(), inst.transform().y(), inst.transform().z());
                n++;
            }
        }
        return n == 0 ? null : out.div(n);
    }

    private static void buildOperationParams(final Container body, final PartOperation.Kind kind) {
        switch (kind) {
            case CLONE -> {
                body.add(new Label(Component.translatable("part.assembly.clone_params"))
                        .color(0xFF8FA0D8));
                addField(body, "part.assembly.clone.tx", cloneTx, v -> cloneTx = v);
                addField(body, "part.assembly.clone.ty", cloneTy, v -> cloneTy = v);
                addField(body, "part.assembly.clone.tz", cloneTz, v -> cloneTz = v);
                addField(body, "part.assembly.clone.rx", cloneRx, v -> cloneRx = v);
                addField(body, "part.assembly.clone.ry", cloneRy, v -> cloneRy = v);
                addField(body, "part.assembly.clone.rz", cloneRz, v -> cloneRz = v);
                body.add(new Button(Component.translatable("part.assembly.create_clone"), () -> {
                    if (createOperation(PartOperation.Kind.CLONE)) {
                        finishPanel();
                        ModelUi.forceRefreshTop();
                        ModelUi.forceRefreshLeft();
                    }
                }).width(Widget.FILL));
            }
            case PATTERN -> {
                body.add(new Label(Component.translatable("part.assembly.pattern_params"))
                        .color(0xFF8FA0D8));
                body.add(new Label(Component.translatable("part.assembly.pattern.pick_hint"))
                        .color(0xFFB9C0EE).overflow(Label.Overflow.WRAP));
                final Button pick1 = new Button(Component.translatable(
                        refPick == RefPick.PATTERN_DIR1
                                ? "part.assembly.pattern.pick_dir1_active"
                                : "part.assembly.pattern.pick_dir1"), () -> {
                    if (refPick == RefPick.PATTERN_DIR1) {
                        refPick = RefPick.NONE;
                        setStatus("part.assembly.ref_pick_cancelled", false);
                    } else {
                        refPick = RefPick.PATTERN_DIR1;
                        setStatus("part.assembly.pattern.pick_dir1_active", false);
                    }
                    ModelUi.forceRefreshLeft();
                });
                pick1.toggled = refPick == RefPick.PATTERN_DIR1;
                pick1.width(Widget.FILL);
                body.add(pick1);
                final Button pick2 = new Button(Component.translatable(
                        refPick == RefPick.PATTERN_DIR2
                                ? "part.assembly.pattern.pick_dir2_active"
                                : "part.assembly.pattern.pick_dir2"), () -> {
                    if (refPick == RefPick.PATTERN_DIR2) {
                        refPick = RefPick.NONE;
                        setStatus("part.assembly.ref_pick_cancelled", false);
                    } else {
                        refPick = RefPick.PATTERN_DIR2;
                        setStatus("part.assembly.pattern.pick_dir2_active", false);
                    }
                    ModelUi.forceRefreshLeft();
                });
                pick2.toggled = refPick == RefPick.PATTERN_DIR2;
                pick2.width(Widget.FILL);
                body.add(pick2);
                addField(body, "part.assembly.pattern.d1x", patD1x, v -> patD1x = v);
                addField(body, "part.assembly.pattern.d1y", patD1y, v -> patD1y = v);
                addField(body, "part.assembly.pattern.d1z", patD1z, v -> patD1z = v);
                addField(body, "part.assembly.pattern.n1", patN1, v -> patN1 = v);
                addField(body, "part.assembly.pattern.s1", patS1, v -> patS1 = v);
                addField(body, "part.assembly.pattern.d2x", patD2x, v -> patD2x = v);
                addField(body, "part.assembly.pattern.d2y", patD2y, v -> patD2y = v);
                addField(body, "part.assembly.pattern.d2z", patD2z, v -> patD2z = v);
                addField(body, "part.assembly.pattern.n2", patN2, v -> patN2 = v);
                addField(body, "part.assembly.pattern.s2", patS2, v -> patS2 = v);
                body.add(new Button(Component.translatable("part.assembly.create_pattern"), () -> {
                    if (createOperation(PartOperation.Kind.PATTERN)) {
                        finishPanel();
                        ModelUi.forceRefreshTop();
                        ModelUi.forceRefreshLeft();
                    }
                }).width(Widget.FILL));
            }
            case MIRROR -> {
                body.add(new Label(Component.translatable("part.assembly.mirror_params"))
                        .color(0xFF8FA0D8));
                body.add(new Label(Component.translatable("part.assembly.mirror.pick_hint"))
                        .color(0xFFB9C0EE).overflow(Label.Overflow.WRAP));
                final Button pickPlane = new Button(Component.translatable(
                        refPick == RefPick.MIRROR_PLANE
                                ? "part.assembly.mirror.pick_active"
                                : "part.assembly.mirror.pick"), () -> {
                    if (refPick == RefPick.MIRROR_PLANE) {
                        refPick = RefPick.NONE;
                        setStatus("part.assembly.ref_pick_cancelled", false);
                    } else {
                        refPick = RefPick.MIRROR_PLANE;
                        setStatus("part.assembly.mirror.pick_active", false);
                    }
                    ModelUi.forceRefreshLeft();
                });
                pickPlane.toggled = refPick == RefPick.MIRROR_PLANE;
                pickPlane.width(Widget.FILL);
                body.add(pickPlane);
                final Container axisRow = new Container();
                axisRow.layout = com.ovo.sablestopnow.client.gui.lib.Layouts.hbox(2, 2);
                axisRow.prefH = 12;
                for (final String axis : List.of("X", "Y", "Z")) {
                    final Button b = new Button(Component.literal(axis), () -> {
                        mirrorAxis = axis;
                        mirrorPickedOrigin = null;
                        mirrorPickedNormal = null;
                        refPick = RefPick.NONE;
                        ModelUi.forceRefreshLeft();
                    });
                    b.toggled = mirrorPickedNormal == null && axis.equals(mirrorAxis);
                    b.width(Widget.FILL);
                    axisRow.add(b);
                }
                body.add(axisRow);
                addField(body, "part.assembly.mirror.offset", mirrorOffset, v -> {
                    mirrorOffset = v;
                    mirrorPickedOrigin = null;
                    mirrorPickedNormal = null;
                });
                body.add(new Label(() -> mirrorPickedNormal == null
                        ? Component.translatable("part.assembly.mirror.axis_now", mirrorAxis)
                        : Component.translatable("part.assembly.mirror.axis_custom"))
                        .color(0xFFB9C0EE));
                body.add(new Button(Component.translatable("part.assembly.create_mirror"), () -> {
                    if (createOperation(PartOperation.Kind.MIRROR)) {
                        finishPanel();
                        ModelUi.forceRefreshTop();
                        ModelUi.forceRefreshLeft();
                    }
                }).width(Widget.FILL));
            }
        }
    }

    private static void addField(final Container body, final String labelKey,
                                 final String initial, final java.util.function.Consumer<String> sink) {
        final TextField field = new TextField(initial);
        field.maxLength(32);
        field.placeholder(labelKey);
        field.changed(sink);
        body.add(new Label(Component.translatable(labelKey)).color(0xFF8FA0D8));
        body.add(field);
    }

    private static boolean createOperation(final PartOperation.Kind kind) {
        final Minecraft mc = Minecraft.getInstance();
        final UUID bodyId = ModelMode.selectedModel();
        if (mc == null || mc.level == null || bodyId == null || SELECTED_SOURCES.isEmpty()) {
            setStatus("part.assembly.need_sources", true);
            ModelUi.forceRefreshLeft();
            return false;
        }
        final PartInstanceData live = PartClientState.instanceData(mc.level.dimension().location());
        for (final UUID id : SELECTED_SOURCES) {
            final PartInstance inst = live == null ? null : live.byId(id);
            if (inst == null || !bodyId.equals(inst.bodyId())) {
                setStatus("part.assembly.need_sources", true);
                ModelUi.forceRefreshLeft();
                return false;
            }
            if (inst.driver() != null) {
                setStatus("part.assembly.linked_source_blocked", true);
                ModelUi.forceRefreshLeft();
                return false;
            }
        }
        final CompoundTag data = new CompoundTag();
        data.putString("kind", kind.name());
        data.put("sources", PartNetworking.uuidList(new ArrayList<>(SELECTED_SOURCES)));
        data.put("params", paramsFor(kind));
        PartNetworking.sendInstanceAction("create_operation", bodyId, UUID.randomUUID(), "", data);
        setStatus("part.assembly.created", false);
        ModelUi.forceRefreshLeft();
        return true;
    }

    /**
     * 当前阵列/克隆/镜像参数下的实时预览实例（不落盘）。
     * 渲染层把它们与真实实例一起画出来，参数一改预览立刻跟变。
     */
    public static List<PartInstance> previewInstances() {
        final PartOperation.Kind kind = switch (function) {
            case CLONE -> PartOperation.Kind.CLONE;
            case PATTERN -> PartOperation.Kind.PATTERN;
            case MIRROR -> PartOperation.Kind.MIRROR;
            default -> null;
        };
        if (kind == null || SELECTED_SOURCES.isEmpty()) {
            return List.of();
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return List.of();
        }
        final UUID bodyId = ModelMode.selectedModel();
        if (bodyId == null) {
            return List.of();
        }
        final ResourceLocation dim = mc.level.dimension().location();
        final List<PartInstance> sources = new ArrayList<>();
        for (final UUID id : SELECTED_SOURCES) {
            final PartInstance inst = PartClientState.instance(dim, id);
            if (inst != null && inst.bodyId().equals(bodyId) && inst.driver() == null) {
                sources.add(inst);
            }
        }
        if (sources.isEmpty()) {
            return List.of();
        }
        final CompoundTag params = paramsFor(kind);
        final org.joml.Vector3d centroid = new org.joml.Vector3d();
        for (final PartInstance src : sources) {
            centroid.add(src.transform().x(), src.transform().y(), src.transform().z());
        }
        centroid.div(sources.size());
        final List<PartInstance> out = new ArrayList<>();
        for (final PartInstance src : sources) {
            final int slots = kind == PartOperation.Kind.PATTERN
                    ? com.ovo.sablestopnow.part.PartOperationMath.slotCount(kind, params) : 1;
            final int firstSlot = kind == PartOperation.Kind.PATTERN ? 1 : 0;
            final int lastSlot = kind == PartOperation.Kind.PATTERN ? slots : 0;
            for (int slot = firstSlot; slot <= lastSlot; slot++) {
                final com.ovo.sablestopnow.part.InstanceTransform next =
                        com.ovo.sablestopnow.part.PartOperationMath.resultTransform(kind, params, src.transform(),
                                centroid, slot);
                if (next == null) {
                    continue;
                }
                final long msb = 0x50524556494557L ^ src.id().getMostSignificantBits()
                        ^ ((long) slot * 0x9E3779B97F4A7C15L);
                final long lsb = src.id().getLeastSignificantBits()
                        ^ ((long) kind.ordinal() * 0xBF58476D1CE4E5B9L);
                out.add(new PartInstance(new UUID(msb, lsb), src.partId(), bodyId, 1,
                        "preview", next, true, true, false, false, null, 0));
            }
        }
        return out;
    }

    public static boolean hasPreview() {
        return !previewInstances().isEmpty();
    }

    private static CompoundTag paramsFor(final PartOperation.Kind kind) {
        final CompoundTag p = new CompoundTag();
        switch (kind) {
            case CLONE -> {
                p.putDouble("tx", number(cloneTx, 2));
                p.putDouble("ty", number(cloneTy, 0));
                p.putDouble("tz", number(cloneTz, 0));
                p.putDouble("rx", number(cloneRx, 0));
                p.putDouble("ry", number(cloneRy, 0));
                p.putDouble("rz", number(cloneRz, 0));
            }
            case PATTERN -> {
                p.putDouble("d1x", number(patD1x, 1));
                p.putDouble("d1y", number(patD1y, 0));
                p.putDouble("d1z", number(patD1z, 0));
                p.putInt("n1", Math.max(1, Math.min(64, integer(patN1, 2))));
                p.putDouble("s1", number(patS1, 2));
                p.putDouble("d2x", number(patD2x, 0));
                p.putDouble("d2y", number(patD2y, 0));
                p.putDouble("d2z", number(patD2z, 1));
                p.putInt("n2", Math.max(1, Math.min(64, integer(patN2, 1))));
                p.putDouble("s2", number(patS2, 2));
            }
            case MIRROR -> {
                if (mirrorPickedOrigin != null && mirrorPickedNormal != null
                        && mirrorPickedNormal.lengthSquared() > 1.0e-12) {
                    final org.joml.Vector3d n = new org.joml.Vector3d(mirrorPickedNormal).normalize();
                    p.putDouble("ox", mirrorPickedOrigin.x);
                    p.putDouble("oy", mirrorPickedOrigin.y);
                    p.putDouble("oz", mirrorPickedOrigin.z);
                    p.putDouble("nx", n.x);
                    p.putDouble("ny", n.y);
                    p.putDouble("nz", n.z);
                } else {
                    final double o = number(mirrorOffset, 0);
                    final double nx = "X".equals(mirrorAxis) ? 1 : 0;
                    final double ny = "Y".equals(mirrorAxis) ? 1 : 0;
                    final double nz = "Z".equals(mirrorAxis) ? 1 : 0;
                    // 轴 + 偏移：平面经过源组质心（偏移 0 = 过质心），否则默认平面在
                    // plot 局部原点、零件在 2e7 处，镜像会直接飞到结构外（R6-6）。
                    final org.joml.Vector3d c = sourceCentroid();
                    final org.joml.Vector3d base = c == null
                            ? new org.joml.Vector3d() : c;
                    base.add(nx * o, ny * o, nz * o);
                    p.putDouble("ox", base.x);
                    p.putDouble("oy", base.y);
                    p.putDouble("oz", base.z);
                    p.putDouble("nx", nx);
                    p.putDouble("ny", ny);
                    p.putDouble("nz", nz);
                }
            }
        }
        return p;
    }

    private static void prefillFrom(final PartOperation op) {
        final CompoundTag p = op.params();
        switch (op.kind()) {
            case CLONE -> {
                cloneTx = fmt(p.getDouble("tx"));
                cloneTy = fmt(p.getDouble("ty"));
                cloneTz = fmt(p.getDouble("tz"));
                cloneRx = fmt(p.getDouble("rx"));
                cloneRy = fmt(p.getDouble("ry"));
                cloneRz = fmt(p.getDouble("rz"));
            }
            case PATTERN -> {
                patD1x = fmt(p.getDouble("d1x"));
                patD1y = fmt(p.getDouble("d1y"));
                patD1z = fmt(p.getDouble("d1z"));
                patN1 = String.valueOf(p.getInt("n1"));
                patS1 = fmt(p.getDouble("s1"));
                patD2x = fmt(p.getDouble("d2x"));
                patD2y = fmt(p.getDouble("d2y"));
                patD2z = fmt(p.getDouble("d2z"));
                patN2 = String.valueOf(p.getInt("n2"));
                patS2 = fmt(p.getDouble("s2"));
            }
            case MIRROR -> {
                final double nx = p.getDouble("nx");
                final double ny = p.getDouble("ny");
                final double nz = p.getDouble("nz");
                if (Math.abs(ny) > Math.abs(nx) && Math.abs(ny) >= Math.abs(nz)) {
                    mirrorAxis = "Y";
                } else if (Math.abs(nz) > Math.abs(nx) && Math.abs(nz) > Math.abs(ny)) {
                    mirrorAxis = "Z";
                } else {
                    mirrorAxis = "X";
                }
                // 已保存平面直接作为“自定义参考平面”回填，编辑时保持精确位置。
                final org.joml.Vector3d n = new org.joml.Vector3d(nx, ny, nz);
                if (n.lengthSquared() > 1.0e-12) {
                    mirrorPickedOrigin = new org.joml.Vector3d(
                            p.getDouble("ox"), p.getDouble("oy"), p.getDouble("oz"));
                    mirrorPickedNormal = n.normalize();
                    final org.joml.Vector3d c = sourceCentroid();
                    final org.joml.Vector3d axis = "X".equals(mirrorAxis)
                            ? new org.joml.Vector3d(1, 0, 0)
                            : "Y".equals(mirrorAxis) ? new org.joml.Vector3d(0, 1, 0)
                                    : new org.joml.Vector3d(0, 0, 1);
                    final org.joml.Vector3d base = c == null ? new org.joml.Vector3d() : c;
                    mirrorOffset = fmt(mirrorPickedOrigin
                            .sub(base, new org.joml.Vector3d()).dot(axis));
                }
            }
        }
    }

    private static String fmt(final double v) {
        if (Math.abs(v - Math.rint(v)) < 1.0e-9) {
            return String.valueOf((long) Math.rint(v));
        }
        return String.format(Locale.ROOT, "%.4f", v);
    }

    private static double number(final String raw, final double fallback) {
        try {
            final double v = Double.parseDouble(raw == null ? "" : raw.trim());
            return Double.isFinite(v) ? v : fallback;
        } catch (final RuntimeException ignored) {
            return fallback;
        }
    }

    private static int integer(final String raw, final int fallback) {
        try {
            return Integer.parseInt(raw == null ? "" : raw.trim());
        } catch (final RuntimeException ignored) {
            return fallback;
        }
    }

    private static String shortId(final UUID id) {
        return id == null ? "?" : id.toString().substring(0, 8);
    }

    public static String signature() {
        final StringBuilder sb = new StringBuilder();
        sb.append(ModelMode.selectedModel()).append('|').append(function)
                .append('|').append(lastStatus)
                .append('|').append(lastStatusError).append('|').append(editingOperationId)
                .append('|').append(inspectedInstance).append('|').append(propNameFor)
                .append('|').append(mirrorAxis)
                .append('|').append(refPick)
                .append('|').append(mirrorPickedOrigin)
                .append('|').append(mirrorPickedNormal)
                .append('#').append(AssemblyMateUi.signature());
        for (final UUID id : SELECTED_SOURCES) {
            sb.append('|').append(id);
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.level != null) {
            final ResourceLocation dim = mc.level.dimension().location();
            final UUID body = ModelMode.selectedModel();
            if (body != null) {
                for (final PartInstance inst : PartClientState.instancesOfBody(dim, body)) {
                    sb.append(';').append(inst.id()).append(':').append(inst.name())
                            .append(':').append(inst.partId()).append(':').append(inst.transform())
                            .append(':').append(inst.visible()).append(inst.translucent())
                            .append(inst.draggable()).append(inst.mateEnabled())
                            .append(':').append(inst.driver());
                }
                final PartInstanceData data = PartClientState.instanceData(dim);
                if (data != null) {
                    for (final PartOperation op : data.operationsOfBody(body)) {
                        sb.append('@').append(op.id()).append(op.kind())
                                .append(op.resultInstanceIds()).append(op.params());
                    }
                }
            }
        }
        return sb.toString();
    }
}
