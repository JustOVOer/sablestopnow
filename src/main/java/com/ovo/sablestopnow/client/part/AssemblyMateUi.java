package com.ovo.sablestopnow.client.part;

import com.ovo.sablestopnow.client.gui.lib.Button;
import com.ovo.sablestopnow.client.gui.lib.Checkbox;
import com.ovo.sablestopnow.client.gui.lib.Container;
import com.ovo.sablestopnow.client.gui.lib.Label;
import com.ovo.sablestopnow.client.gui.lib.Layouts;
import com.ovo.sablestopnow.client.gui.lib.Separator;
import com.ovo.sablestopnow.client.gui.lib.TextField;
import com.ovo.sablestopnow.client.gui.lib.Widget;
import com.ovo.sablestopnow.client.model.BoxPick;
import com.ovo.sablestopnow.client.model.ModelCamera;
import com.ovo.sablestopnow.client.model.ModelMode;
import com.ovo.sablestopnow.client.model.ModelTools;
import com.ovo.sablestopnow.client.model.ModelUi;
import com.ovo.sablestopnow.part.AssemblyMate;
import com.ovo.sablestopnow.part.AssemblyMateClientState;
import com.ovo.sablestopnow.part.AssemblyMateKind;
import com.ovo.sablestopnow.part.AssemblyMateNetworking;
import com.ovo.sablestopnow.part.AssemblyMateSolver;
import com.ovo.sablestopnow.part.BodyGeomRef;
import com.ovo.sablestopnow.part.InstanceTransform;
import com.ovo.sablestopnow.part.MateEndpoint;
import com.ovo.sablestopnow.part.MateGeomKind;
import com.ovo.sablestopnow.part.PartClientState;
import com.ovo.sablestopnow.part.PartGeomRef;
import com.ovo.sablestopnow.part.PartInstance;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 装配体 tab 的新配合 UI 与选点流程（P5，§6.4；按用户反馈 #8 调整顺序）。
 *
 * <p>新流程：点击配合功能 → **先在模型上直接选择两个重建出来的几何元素**（面/棱/点，
 * 不同实例；一端可为所在结构面）→ 左栏只列出这对元素**可用的配合类型** → 选择类型、
 * 调整距离/角度/反转 → 点击左栏底部「完成」保存并关闭；「取消」直接关闭并放弃。
 */
public final class AssemblyMateUi {

    /** 已选端点（带所属 body 与显示标签）。 */
    public record DraftEndpoint(UUID bodyId, MateEndpoint endpoint, String label) {
    }

    private static boolean active;
    private static boolean awaitingBody;
    @Nullable
    private static AssemblyMateKind draftKind;
    @Nullable
    private static UUID draftBodyId;
    private static final List<DraftEndpoint> DRAFT_ENDPOINTS = new ArrayList<>();
    @Nullable
    private static UUID editingMateId;
    private static boolean draftFlip;
    private static boolean draftEnabled = true;
    private static String draftValue = "1";
    @Nullable
    private static UUID highlightedMateId;
    @Nullable
    private static UUID hoveredMateId;
    private static final UUID PREVIEW_MATE_ID =
            new UUID(0x50524556494557L, 0x4D41544550524556L);
    /** 预览移动动画时长（纳秒）。 */
    private static final long PREVIEW_ANIM_NANOS = 350_000_000L;
    /** 点击创建后把预览终点保持到服务端实例同步到达（纳秒）。 */
    private static final long PREVIEW_HOLD_NANOS = 1_800_000_000L;

    private record PreviewAnim(InstanceTransform from, InstanceTransform to, long startNanos) {
    }

    private static final Map<UUID, PreviewAnim> PREVIEW_ANIMS = new LinkedHashMap<>();
    private static final Map<UUID, InstanceTransform> PREVIEW_DISPLAY = new LinkedHashMap<>();
    private static final Map<UUID, InstanceTransform> PREVIEW_HOLD = new LinkedHashMap<>();
    private static long previewHoldUntil;

    private static String lastStatus = "";
    private static boolean lastStatusError;
    private static String lastStatusDetail = "";
    private static String lastClientSignature = "";

    private AssemblyMateUi() {
    }

    // ============ 状态访问 ============

    public static boolean active() {
        return active;
    }

    /** 是否在等待用户先点选物理结构（点击“配合”时还没选结构）。 */
    public static boolean awaitingBody() {
        return awaitingBody;
    }

    @Nullable
    public static AssemblyMateKind draftKind() {
        return draftKind;
    }

    @Nullable
    public static UUID highlightedMateId() {
        return highlightedMateId;
    }

    @Nullable
    public static UUID hoveredMateId() {
        return hoveredMateId;
    }

    /** 右树悬停配合行：高亮该配合引用的零件实例。 */
    public static void setHoveredMate(@Nullable final UUID id) {
        hoveredMateId = id;
    }

    public static boolean isEditing(final UUID mateId) {
        return mateId != null && mateId.equals(editingMateId);
    }

    public static List<DraftEndpoint> selectedEndpoints() {
        return List.copyOf(DRAFT_ENDPOINTS);
    }

    public static void setHighlightedMate(@Nullable final UUID id) {
        highlightedMateId = id;
        ModelUi.forceRefreshLeft();
        ModelUi.forceRefreshTree();
    }

    public static String statusKey() {
        return lastStatus;
    }

    public static boolean statusError() {
        return lastStatusError;
    }

    public static String statusDetail() {
        return lastStatusDetail;
    }

    // ============ 开始 / 编辑 / 取消 ============

    /** 点击装配体 tab「配合」功能：进入“先选元素”的状态。 */
    public static void begin() {
        final UUID body = ModelMode.selectedModel();
        if (body == null) {
            // 还没选物理结构：保持功能面板等待；用户点选模型/结构方块后自动进入选元素。
            active = false;
            awaitingBody = true;
            draftKind = null;
            draftBodyId = null;
            DRAFT_ENDPOINTS.clear();
            editingMateId = null;
            GeomPick.clear();
            if (ModelTools.MATE_PICK.equals(ModelMode.tool())) {
                ModelMode.setTool(ModelTools.NONE);
            }
            setStatus("part.mate.error.body_missing", true, "");
            ModelUi.showLeftPanel();
            ModelUi.forceRefreshLeft();
            return;
        }
        active = true;
        awaitingBody = false;
        draftKind = null;
        draftBodyId = body;
        DRAFT_ENDPOINTS.clear();
        editingMateId = null;
        draftFlip = false;
        draftEnabled = true;
        draftValue = "1";
        highlightedMateId = null;
        if (ModelMode.isOn()) {
            ModelMode.setTool(ModelTools.MATE_PICK);
        }
        setStatus("part.mate.pick_first", false, "");
        ModelUi.showLeftPanel();
        ModelUi.forceRefreshLeft();
        ModelUi.forceRefreshTree();
    }

    public static void edit(final AssemblyMate mate) {
        if (mate == null) {
            return;
        }
        AssemblyUi.openMates();
        active = true;
        awaitingBody = false;
        draftKind = mate.kind();
        draftBodyId = mate.bodyId();
        DRAFT_ENDPOINTS.clear();
        DRAFT_ENDPOINTS.add(new DraftEndpoint(mate.bodyId(), mate.a(),
                labelForEndpoint(mate.bodyId(), mate.a())));
        DRAFT_ENDPOINTS.add(new DraftEndpoint(mate.bodyId(), mate.b(),
                labelForEndpoint(mate.bodyId(), mate.b())));
        editingMateId = mate.id();
        draftFlip = mate.flip();
        draftEnabled = mate.enabled();
        draftValue = fmt(mate.value());
        highlightedMateId = mate.id();
        if (ModelMode.isOn()) {
            ModelMode.setTool(ModelTools.MATE_PICK);
            ModelMode.selectModel(mate.bodyId());
        }
        setStatus("part.mate.editing", false, "");
        ModelUi.showLeftPanel();
        ModelUi.forceRefreshLeft();
        ModelUi.forceRefreshTree();
    }

    public static void resetPicks() {
        DRAFT_ENDPOINTS.clear();
        draftKind = null;
        setStatus("part.mate.pick_first", false, "");
        ModelUi.forceRefreshLeft();
    }

    /** 取消/退出：清空草稿、关闭配合功能界面并回到左栏基本页面。 */
    public static void cancel() {
        final boolean had = active || awaitingBody || ModelTools.MATE_PICK.equals(ModelMode.tool());
        resetSilent();
        AssemblyUi.resetFunction();
        if (had && ModelTools.MATE_PICK.equals(ModelMode.tool())) {
            ModelMode.setTool(ModelTools.NONE);
        }
        ModelUi.forceRefreshTop();
        ModelUi.forceRefreshLeft();
        ModelUi.forceRefreshTree();
    }

    /** 关闭模型模式 / 切换上下文时清空状态，不主动改工具、不主动关面板。 */
    public static void resetSilent() {
        active = false;
        awaitingBody = false;
        draftKind = null;
        draftBodyId = null;
        DRAFT_ENDPOINTS.clear();
        editingMateId = null;
        draftFlip = false;
        draftEnabled = true;
        highlightedMateId = null;
        hoveredMateId = null;
        PREVIEW_ANIMS.clear();
        PREVIEW_DISPLAY.clear();
        PREVIEW_HOLD.clear();
        previewHoldUntil = 0L;
        GeomPick.clear();
    }

    /** 离开装配体 tab 时取消选点（避免在别的 tab 拦截模型点击）。 */
    public static void cancelIfLeavingAssembly() {
        if (active) {
            cancel();
        }
    }

    // ============ 类型可用性（先选元素后选类型） ============

    public static List<AssemblyMateKind> availableKinds() {
        final List<AssemblyMateKind> out = new ArrayList<>();
        if (DRAFT_ENDPOINTS.size() < 2) {
            return out;
        }
        final MateEndpoint a = DRAFT_ENDPOINTS.get(0).endpoint();
        final MateEndpoint b = DRAFT_ENDPOINTS.get(1).endpoint();
        for (final AssemblyMateKind kind : AssemblyMateKind.values()) {
            if (AssemblyMateSolver.compatible(kind, a.geom().kind(), b.geom().kind())) {
                out.add(kind);
            }
        }
        return out;
    }

    /** 计算当前草稿配合的目标实例位姿（不改真实数据）；无效/冲突时返回空表。 */
    private static Map<UUID, InstanceTransform> draftTargets(final Minecraft mc) {
        if (mc == null || mc.level == null || !active || draftKind == null
                || draftBodyId == null || DRAFT_ENDPOINTS.size() < 2) {
            return Map.of();
        }
        final List<AssemblyMateKind> usable = availableKinds();
        if (!usable.contains(draftKind)) {
            return Map.of();
        }
        double value = 0.0;
        if (draftKind.needsValue()) {
            try {
                value = Double.parseDouble(draftValue == null ? "" : draftValue.trim());
            } catch (final RuntimeException ignored) {
                return Map.of();
            }
            if (!Double.isFinite(value)
                    || (draftKind == AssemblyMateKind.ANGLE && Math.abs(value) > 180.0)) {
                return Map.of();
            }
        }
        final ResourceLocation dimension = mc.level.dimension().location();
        final List<PartInstance> instances = PartClientState.instancesOfBody(dimension, draftBodyId);
        if (instances.isEmpty()) {
            return Map.of();
        }
        final UUID id = editingMateId != null ? editingMateId : PREVIEW_MATE_ID;
        final AssemblyMate existing = editingMateId != null
                ? AssemblyMateClientState.byId(dimension, editingMateId) : null;
        final int number = existing == null ? 0 : existing.number();
        final AssemblyMate draft = new AssemblyMate(id, draftBodyId, number, draftKind,
                DRAFT_ENDPOINTS.get(0).endpoint(), DRAFT_ENDPOINTS.get(1).endpoint(),
                value, draftFlip, draftEnabled, true, existing == null ? "" : existing.name());
        final List<AssemblyMate> mates = new ArrayList<>(
                AssemblyMateClientState.ofBody(dimension, draftBodyId));
        mates.removeIf(mate -> mate.id().equals(id));
        mates.add(draft);
        AssemblyMateSolver.SolveResult result =
                AssemblyMateSolver.solveBody(draftBodyId, instances, mates);
        if (!result.converged() && (draftKind == AssemblyMateKind.COINCIDENT
                || draftKind == AssemblyMateKind.DISTANCE
                || draftKind == AssemblyMateKind.ANGLE)) {
            // R7-3：另一侧已固定且当前零件旋转被锁死时，两个相向面的法线是反向的；
            // 默认 flip 会要求零件转 180° 而失败。默认方向失败则尝试反向对齐（服务端
            // apply 会同样自动对齐并保存实际 flip），预览与创建结果保持一致。
            final AssemblyMate flipped = new AssemblyMate(id, draftBodyId, number, draftKind,
                    DRAFT_ENDPOINTS.get(0).endpoint(), DRAFT_ENDPOINTS.get(1).endpoint(),
                    value, !draftFlip, draftEnabled, true,
                    existing == null ? "" : existing.name());
            mates.remove(draft);
            mates.add(flipped);
            result = AssemblyMateSolver.solveBody(draftBodyId, instances, mates);
        }
        if (!result.converged()) {
            return Map.of();
        }
        final Map<UUID, InstanceTransform> previews = new LinkedHashMap<>();
        for (final PartInstance instance : instances) {
            final InstanceTransform next = result.transforms().get(instance.id());
            if (next != null && !next.approxEquals(instance.transform(), 1.0e-6)) {
                previews.put(instance.id(), next);
            }
        }
        return previews;
    }

    /**
     * 每帧推进配合预览动画：草稿目标变化时从当前预览位姿缓动过去；预览开始时从实
     * 例原位缓动过去。返回的显示位姿由 {@link #previewTransforms()} 提供给渲染层。
     */
    private static void updatePreview(final Minecraft mc) {
        final long now = System.nanoTime();
        if (!PREVIEW_HOLD.isEmpty()) {
            if (mc == null || mc.level == null || now > previewHoldUntil) {
                PREVIEW_HOLD.clear();
            } else {
                final ResourceLocation dimension = mc.level.dimension().location();
                PREVIEW_HOLD.entrySet().removeIf(entry -> {
                    final PartInstance live = PartClientState.instance(dimension, entry.getKey());
                    return live == null || live.transform().approxEquals(entry.getValue(), 1.0e-5);
                });
            }
        }
        final Map<UUID, InstanceTransform> targets = draftTargets(mc);
        if (targets.isEmpty()) {
            PREVIEW_ANIMS.clear();
            PREVIEW_DISPLAY.clear();
            return;
        }
        PREVIEW_HOLD.clear();
        final ResourceLocation dimension = mc.level.dimension().location();
        PREVIEW_ANIMS.keySet().removeIf(id -> !targets.containsKey(id));
        for (final Map.Entry<UUID, InstanceTransform> entry : targets.entrySet()) {
            final UUID id = entry.getKey();
            final InstanceTransform target = entry.getValue();
            final PreviewAnim anim = PREVIEW_ANIMS.get(id);
            if (anim == null) {
                final PartInstance live = PartClientState.instance(dimension, id);
                final InstanceTransform from = live == null ? target : live.transform();
                PREVIEW_ANIMS.put(id, new PreviewAnim(from, target, now));
            } else if (!anim.to().approxEquals(target, 1.0e-5)) {
                final InstanceTransform current = previewPose(anim, now);
                PREVIEW_ANIMS.put(id, new PreviewAnim(current, target, now));
            }
        }
        PREVIEW_DISPLAY.clear();
        for (final Map.Entry<UUID, PreviewAnim> entry : PREVIEW_ANIMS.entrySet()) {
            PREVIEW_DISPLAY.put(entry.getKey(), previewPose(entry.getValue(), now));
        }
    }

    private static InstanceTransform previewPose(final PreviewAnim anim, final long now) {
        final double t = Math.max(0.0, Math.min(1.0,
                (double) (now - anim.startNanos()) / PREVIEW_ANIM_NANOS));
        if (t >= 1.0) {
            return anim.to();
        }
        final double eased = 1.0 - Math.pow(1.0 - t, 3.0);
        return interpolate(anim.from(), anim.to(), eased);
    }

    private static InstanceTransform interpolate(final InstanceTransform from,
                                                  final InstanceTransform to,
                                                  final double t) {
        final double x = from.x() + (to.x() - from.x()) * t;
        final double y = from.y() + (to.y() - from.y()) * t;
        final double z = from.z() + (to.z() - from.z()) * t;
        double ax = from.qx();
        double ay = from.qy();
        double az = from.qz();
        double aw = from.qw();
        double bx = to.qx();
        double by = to.qy();
        double bz = to.qz();
        double bw = to.qw();
        if (ax * bx + ay * by + az * bz + aw * bw < 0.0) {
            bx = -bx;
            by = -by;
            bz = -bz;
            bw = -bw;
        }
        double qx = ax + (bx - ax) * t;
        double qy = ay + (by - ay) * t;
        double qz = az + (bz - az) * t;
        double qw = aw + (bw - aw) * t;
        final double len = Math.sqrt(qx * qx + qy * qy + qz * qz + qw * qw);
        if (len > 1.0e-12) {
            qx /= len;
            qy /= len;
            qz /= len;
            qw /= len;
        } else {
            qx = to.qx();
            qy = to.qy();
            qz = to.qz();
            qw = to.qw();
        }
        final boolean mirrored = from.mirrored() == to.mirrored()
                ? to.mirrored() : (t >= 0.5 ? to.mirrored() : from.mirrored());
        return new InstanceTransform(x, y, z, qx, qy, qz, qw, mirrored);
    }

    /** 当前渲染层使用的预览位姿（活动预览 + 点击后等待服务端同步的保持位姿）。 */
    public static Map<UUID, InstanceTransform> previewTransforms() {
        if (PREVIEW_HOLD.isEmpty()) {
            return PREVIEW_DISPLAY.isEmpty() ? Map.of() : Map.copyOf(PREVIEW_DISPLAY);
        }
        final Map<UUID, InstanceTransform> out = new LinkedHashMap<>(PREVIEW_HOLD);
        out.putAll(PREVIEW_DISPLAY);
        return out;
    }

    /** 该实例当前是否正显示半透明预览（不含点击后的保持阶段）。 */
    public static boolean isPreviewActive(final UUID instanceId) {
        return instanceId != null && PREVIEW_ANIMS.containsKey(instanceId);
    }

    /** 点击创建时把当前草稿的目标位姿交给外部保持，避免预览先消失再播一次动画。 */
    private static Map<UUID, InstanceTransform> takeDraftTargets() {
        final Minecraft mc = Minecraft.getInstance();
        return draftTargets(mc);
    }

    private static void holdPreviewTargets(final Map<UUID, InstanceTransform> targets) {
        PREVIEW_HOLD.clear();
        if (targets != null && !targets.isEmpty()) {
            PREVIEW_HOLD.putAll(targets);
            previewHoldUntil = System.nanoTime() + PREVIEW_HOLD_NANOS;
        } else {
            previewHoldUntil = 0L;
        }
    }

    /** 左栏点击“可用配合类型”：只选中类型并显示参数，点底部“完成”才真正保存。 */
    public static void chooseKind(final AssemblyMateKind kind) {
        if (DRAFT_ENDPOINTS.size() < 2) {
            setStatus("part.mate.error.need_two", true, "");
            ModelUi.forceRefreshLeft();
            return;
        }
        if (kind == null || !availableKinds().contains(kind)) {
            setStatus("part.mate.error.unsupported", true, "");
            ModelUi.forceRefreshLeft();
            return;
        }
        if (draftKind != kind) {
            draftKind = kind;
            if (kind.needsValue()) {
                draftValue = defaultText(kind);
            }
        }
        setStatus("part.mate.ready_apply", false, "");
        ModelUi.forceRefreshLeft();
    }

    // ============ 每帧拾取 / 点击 ============

    public static void tick(final Minecraft mc) {
        updatePreview(mc);
        if (mc != null && mc.level != null) {
            final String sig = AssemblyMateClientState.signature();
            if (!sig.equals(lastClientSignature)) {
                lastClientSignature = sig;
                ModelUi.forceRefreshLeft();
                ModelUi.forceRefreshTree();
            }
        }
        if (awaitingBody) {
            GeomPick.clear();
            if (ModelMode.selectedModel() != null) {
                // 用户已经通过视图/右树选定物理结构：自动清掉“未选择物理结构”并开始选元素。
                begin();
            }
            return;
        }
        if (!active || draftBodyId == null) {
            GeomPick.clear();
            return;
        }
        final UUID selected = ModelMode.selectedModel();
        if (selected != null && !selected.equals(draftBodyId)) {
            resetSilent();
            if (ModelTools.MATE_PICK.equals(ModelMode.tool())) {
                ModelMode.setTool(ModelTools.NONE);
            }
            ModelUi.forceRefreshLeft();
            return;
        }
        if (mc == null || mc.screen != null || ModelUi.pointerOverPanel()) {
            GeomPick.clear();
            return;
        }
        final MateEndpoint first = DRAFT_ENDPOINTS.isEmpty() ? null
                : DRAFT_ENDPOINTS.get(0).endpoint();
        GeomPick.update(mc, draftBodyId, first);
    }

    /** true 表示本次点击被配合选点消费。 */
    public static boolean onWorldClick() {
        if (awaitingBody) {
            final Minecraft mc = Minecraft.getInstance();
            UUID body = null;
            if (mc != null && mc.level != null) {
                final BoxPick.Hit partHit = BoxPick.nearest(mc);
                if (partHit != null && partHit.body() != null) {
                    body = partHit.body();
                } else {
                    final var hovered = ModelMode.hovered();
                    if (hovered != null && hovered.body() != null) {
                        body = hovered.body().getUniqueId();
                    }
                }
            }
            if (body != null) {
                ModelMode.selectModel(body);
                begin();
            } else {
                setStatus("part.mate.error.body_missing", true, "");
                ModelUi.forceRefreshLeft();
            }
            return true;
        }
        if (!active || draftBodyId == null) {
            return false;
        }
        final GeomPick.Hit hit = GeomPick.hover();
        if (hit == null) {
            setStatus("part.mate.pick_none", true, "");
            ModelUi.forceRefreshLeft();
            return true;
        }
        if (!draftBodyId.equals(hit.bodyId())) {
            setStatus("part.mate.error.other_body", true, "");
            ModelUi.forceRefreshLeft();
            return true;
        }
        if (DRAFT_ENDPOINTS.size() >= 2) {
            setStatus("part.mate.already_two", true, "");
            ModelUi.forceRefreshLeft();
            return true;
        }
        final MateEndpoint endpoint = hit.endpoint();
        final MateEndpoint first = DRAFT_ENDPOINTS.isEmpty()
                ? null : DRAFT_ENDPOINTS.get(0).endpoint();
        final String validate = validateEndpoint(endpoint, first);
        if (validate != null) {
            setStatus(validate, true, "");
            ModelUi.forceRefreshLeft();
            return true;
        }
        if (first != null && !hasAnyKind(first, endpoint)) {
            setStatus("part.mate.error.unsupported", true, "");
            ModelUi.forceRefreshLeft();
            return true;
        }
        DRAFT_ENDPOINTS.add(new DraftEndpoint(hit.bodyId(), endpoint, hit.label()));
        // 重新选择两端时，类型要等选完元素后再选（用户反馈 #8）。
        draftKind = null;
        setStatus(DRAFT_ENDPOINTS.size() < 2 ? "part.mate.pick_second"
                : "part.mate.ready_pick_kind", false, "");
        ModelUi.forceRefreshLeft();
        return true;
    }

    private static boolean hasAnyKind(final MateEndpoint a, final MateEndpoint b) {
        if (a == null || b == null) {
            return false;
        }
        for (final AssemblyMateKind kind : AssemblyMateKind.values()) {
            if (AssemblyMateSolver.compatible(kind, a.geom().kind(), b.geom().kind())) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    private static String validateEndpoint(final MateEndpoint endpoint,
                                           @Nullable final MateEndpoint first) {
        if (endpoint == null) {
            return "part.mate.error.endpoint";
        }
        if (endpoint.isBody()) {
            if (!endpoint.body().bodyId().equals(draftBodyId)) {
                return "part.mate.error.other_body";
            }
        } else {
            final PartInstance inst = liveInstance(endpoint.part().instanceId());
            if (inst == null || !inst.bodyId().equals(draftBodyId)
                    || inst.driver() != null || !inst.mateEnabled()) {
                return "part.mate.error.endpoint";
            }
        }
        if (first == null) {
            return null;
        }
        if (first.isBody() && endpoint.isBody()) {
            return "part.mate.error.need_part";
        }
        if (first.isPart() && endpoint.isPart()
                && first.part().instanceId().equals(endpoint.part().instanceId())) {
            return "part.mate.error.same_instance";
        }
        return null;
    }

    // ============ 应用 / 反馈 ============

    /** 底部“完成”调用：保存配合并关闭左栏。返回 true 表示已提交。 */
    public static boolean apply() {
        if (!active || draftBodyId == null || DRAFT_ENDPOINTS.size() < 2) {
            setStatus("part.mate.error.need_two", true, "");
            ModelUi.forceRefreshLeft();
            return false;
        }
        if (draftKind == null) {
            setStatus("part.mate.select_kind_after", true, "");
            ModelUi.forceRefreshLeft();
            return false;
        }
        if (!availableKinds().contains(draftKind)) {
            setStatus("part.mate.error.unsupported", true, "");
            ModelUi.forceRefreshLeft();
            return false;
        }
        double value = 0.0;
        if (draftKind.needsValue()) {
            try {
                value = Double.parseDouble(draftValue == null ? "" : draftValue.trim());
            } catch (final RuntimeException ignored) {
                value = Double.NaN;
            }
            // R6-9：距离/角度允许负数（符号表达面与面/方向之间的有向关系；
            // 复选框“反转”只管零件相对面的朝向）。
            if (!Double.isFinite(value)
                    || (draftKind == AssemblyMateKind.ANGLE && Math.abs(value) > 180.0)) {
                setStatus("part.mate.error.value", true, "");
                ModelUi.forceRefreshLeft();
                return false;
            }
        }
        final UUID id = editingMateId != null ? editingMateId : UUID.randomUUID();
        final AssemblyMate existing = AssemblyMateClientState.byId(dim(), id);
        final String name = existing == null ? "" : existing.name();
        final int number = existing == null ? 0 : existing.number();
        final AssemblyMate mate = new AssemblyMate(id, draftBodyId, number, draftKind,
                DRAFT_ENDPOINTS.get(0).endpoint(), DRAFT_ENDPOINTS.get(1).endpoint(),
                value, draftFlip, draftEnabled, true, name);
        setStatus("part.mate.sending", false, "");
        // 预览已经用动画把零件移到了目标位姿；点击创建后不再播放第二段动画，
        // 只需把预览终点保持到服务端权威实例同步到达，避免预览先消失造成回弹。
        final Map<UUID, InstanceTransform> previewTargets = takeDraftTargets();
        AssemblyMateNetworking.sendApply(mate);
        resetSilent();
        holdPreviewTargets(previewTargets);
        // 保存后关闭配合功能界面，回到左栏基本页面（用户反馈 R4-4/R4-7）。
        AssemblyUi.resetFunction();
        if (ModelTools.MATE_PICK.equals(ModelMode.tool())) {
            ModelMode.setTool(ModelTools.NONE);
        }
        ModelUi.forceRefreshTop();
        ModelUi.forceRefreshLeft();
        ModelUi.forceRefreshTree();
        return true;
    }

    /** 由客户端反馈包反射调用。 */
    public static void onFeedback(final String key, final boolean error, final String detail) {
        lastStatus = key == null ? "" : key;
        lastStatusError = error;
        lastStatusDetail = detail == null ? "" : detail;
        if (error) {
            // 创建/修改被拒绝或冲突：立即撤掉点击后保持的预览终点位姿。
            PREVIEW_HOLD.clear();
            previewHoldUntil = 0L;
        }
        ModelUi.forceRefreshLeft();
        ModelUi.forceRefreshTree();
    }

    private static void setStatus(final String key, final boolean error, final String detail) {
        lastStatus = key == null ? "" : key;
        lastStatusError = error;
        lastStatusDetail = detail == null ? "" : detail;
    }

    private static void setStatusElse(final String key, final boolean error) {
        setStatus(key, error, "");
    }

    // ============ 左栏 UI ============

    public static void buildLeft(final Container body, final UUID bodyId) {
        body.add(new Separator());
        body.add(new Label(Component.translatable("part.mate.title")).color(0xFF8FA0D8));
        body.add(new Label(Component.translatable("part.mate.hint_select_first"))
                .color(0xFFB9C0EE).overflow(Label.Overflow.WRAP));
        if (!active || draftBodyId == null || !draftBodyId.equals(bodyId)) {
            if (awaitingBody) {
                body.add(new Label(Component.translatable("part.mate.await_body"))
                        .color(0xFFFFCC55).overflow(Label.Overflow.WRAP));
            } else {
                body.add(new Button(Component.translatable("part.mate.start"),
                        () -> {
                            if (bodyId != null) {
                                ModelMode.selectModel(bodyId);
                            }
                            begin();
                        }).width(Widget.FILL));
            }
            if (!lastStatus.isEmpty()) {
                addStatus(body);
            }
            return;
        }
        if (editingMateId != null) {
            final AssemblyMate editing = AssemblyMateClientState.byId(dim(), editingMateId);
            if (editing != null) {
                body.add(new Label(displayName(editing)).color(0xFFFFCC55));
            }
        }
        final int count = DRAFT_ENDPOINTS.size();
        for (int i = 0; i < count; i++) {
            final int index = i + 1;
            final String label = DRAFT_ENDPOINTS.get(i).label();
            body.add(new Label(() -> Component.translatable("part.mate.picked_row",
                    index, label)).color(0xFF7CE7FF).overflow(Label.Overflow.WRAP));
        }
        if (count < 2) {
            body.add(new Label(Component.translatable(count == 0
                    ? "part.mate.pick_first" : "part.mate.pick_second"))
                    .color(0xFFB9C0EE));
            final Button clear = new Button(Component.translatable("part.mate.reset_picks"),
                    AssemblyMateUi::resetPicks);
            clear.enabled = count > 0;
            clear.width(Widget.FILL);
            body.add(clear);
            body.add(new Button(Component.translatable("part.mate.cancel"),
                    AssemblyMateUi::cancel).width(Widget.FILL));
            if (!lastStatus.isEmpty()) {
                addStatus(body);
            }
            return;
        }
        final List<AssemblyMateKind> usable = availableKinds();
        if (usable.isEmpty()) {
            body.add(new Label(Component.translatable("part.mate.no_kind"))
                    .color(0xFFFF6655).overflow(Label.Overflow.WRAP));
        } else {
            body.add(new Label(Component.translatable("part.mate.choose_kind_after"))
                    .color(0xFFFFCC55));
            for (int i = 0; i < usable.size(); i += 2) {
                final Container row = new Container();
                row.layout = Layouts.hbox(2, 2);
                row.prefH = 13;
                for (int k = i; k < Math.min(i + 2, usable.size()); k++) {
                    final AssemblyMateKind kind = usable.get(k);
                    final Button btn = new Button(Component.translatable(kind.labelKey()),
                            () -> chooseKind(kind));
                    btn.toggled = kind == draftKind;
                    btn.width(Widget.FILL);
                    row.add(btn);
                }
                body.add(row);
            }
        }
        if (draftKind != null) {
            final AssemblyMateKind chosen = draftKind;
            body.add(new Label(Component.translatable("part.mate.current",
                    Component.translatable(chosen.labelKey()))).color(0xFFFFCC55));
            if (chosen.needsValue()) {
                final String key = chosen == AssemblyMateKind.ANGLE
                        ? "part.mate.value.angle" : "part.mate.value.distance";
                body.add(new Label(Component.translatable(key)).color(0xFF8FA0D8));
                final TextField field = new TextField(draftValue);
                field.maxLength(24);
                field.numeric();
                field.placeholder(key);
                field.changed(v -> draftValue = v);
                body.add(field);
            }
            body.add(new Checkbox(() -> draftFlip, on -> draftFlip = on,
                    () -> Component.translatable("part.mate.flip")));
            body.add(new Label(Component.translatable(editingMateId != null
                    ? "part.mate.finish_hint_edit" : "part.mate.finish_hint"))
                    .color(0xFF88DD99).overflow(Label.Overflow.WRAP));
        }
        final boolean editing = editingMateId != null;
        final Button create = new Button(Component.translatable(editing
                ? "part.mate.apply_changes" : "part.mate.create"), AssemblyMateUi::apply);
        create.enabled = draftKind != null && usable.contains(draftKind);
        create.width(Widget.FILL);
        body.add(create);
        body.add(new Button(Component.translatable("part.mate.reset_picks"),
                AssemblyMateUi::resetPicks).width(Widget.FILL));
        body.add(new Button(Component.translatable("part.mate.cancel"),
                AssemblyMateUi::cancel).width(Widget.FILL));
        if (!lastStatus.isEmpty()) {
            addStatus(body);
        }
    }

    private static void addStatus(final Container body) {
        final String key = lastStatus;
        final boolean error = lastStatusError;
        final String detail = lastStatusDetail == null ? "" : lastStatusDetail;
        final Component status = Component.translatable(key);
        final Component full = detail.isEmpty()
                ? status : status.copy().append(Component.literal(" · " + detail));
        body.add(new Label(() -> full)
                .color(error ? 0xFFFF6655 : 0xFF88DD99)
                .overflow(Label.Overflow.WRAP));
    }

    // ============ 工具 ============

    @Nullable
    private static PartInstance liveInstance(final UUID id) {
        if (id == null) {
            return null;
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return null;
        }
        return PartClientState.instance(mc.level.dimension().location(), id);
    }

    private static ResourceLocation dim() {
        final Minecraft mc = Minecraft.getInstance();
        return mc == null || mc.level == null
                ? ResourceLocation.fromNamespaceAndPath("minecraft", "overworld")
                : mc.level.dimension().location();
    }

    private static String defaultText(final AssemblyMateKind kind) {
        return kind == AssemblyMateKind.ANGLE ? "90" : kind == AssemblyMateKind.DISTANCE ? "1" : "0";
    }

    public static String labelForEndpoint(final UUID bodyId, final MateEndpoint endpoint) {
        if (endpoint == null) {
            return "?";
        }
        final Minecraft mc = Minecraft.getInstance();
        final ResourceLocation dim = mc == null || mc.level == null
                ? ResourceLocation.fromNamespaceAndPath("minecraft", "overworld")
                : mc.level.dimension().location();
        if (endpoint.isPart()) {
            final PartGeomRef ref = endpoint.part();
            final PartInstance inst = PartClientState.instance(dim, ref.instanceId());
            final String name = inst == null ? shortId(ref.instanceId())
                    : inst.name() + " #" + inst.instanceNo();
            return name + " · " + geomName(ref.geom().kind());
        }
        final BodyGeomRef ref = endpoint.body();
        return Component.translatable("part.mate.body_face").getString() + " · "
                + geomName(ref.geom().kind());
    }

    private static String geomName(final MateGeomKind kind) {
        return Component.translatable("part.mate.geom." + kind.id()).getString();
    }

    public static String statusKey(final AssemblyMateSolver.Status status) {
        return switch (status) {
            case ACTIVE -> "part.mate.status.active";
            case DISABLED -> "part.mate.status.disabled";
            case INVALID -> "part.mate.status.invalid";
            case SUPPRESSED -> "part.mate.status.suppressed";
            case DANGLING -> "part.mate.status.dangling";
        };
    }

    private static String shortId(final UUID id) {
        return id == null ? "?" : id.toString().substring(0, 8);
    }

    /** 配合的编号 + 类型 + 参数显示文本（右树 / 右键菜单共用）。 */
    public static Component displayName(final AssemblyMate mate) {
        if (mate == null) {
            return Component.empty();
        }
        final String number = mate.number() > 0
                ? "#" + mate.number() : Component.translatable("part.mate.none").getString();
        // 编号文本自身已带 "#"；翻译模板只负责拼接，避免出现 "##1"。
        Component label = Component.translatable("part.mate.tree_label", number,
                Component.translatable(mate.kind().labelKey()));
        if (mate.kind().needsValue()) {
            label = label.copy().append(Component.literal(" " + fmt(mate.value())));
        }
        if (mate.flip()) {
            label = label.copy().append(Component.literal(" ⇄"));
        }
        if (!mate.enabled()) {
            label = label.copy().append(Component.translatable("part.mate.tree_disabled"));
        }
        if (!mate.valid()) {
            label = label.copy().append(Component.translatable("part.mate.tree_invalid"));
        }
        return label;
    }

    private static String fmt(final double v) {
        if (Math.abs(v - Math.rint(v)) < 1.0e-9) {
            return String.valueOf((long) Math.rint(v));
        }
        return String.format(Locale.ROOT, "%.4f", v);
    }

    public static String signature() {
        final StringBuilder sb = new StringBuilder();
        sb.append(active).append('|').append(awaitingBody).append('|')
                .append(draftKind).append('|').append(draftBodyId)
                .append('|').append(editingMateId).append('|').append(draftFlip)
                .append('|').append(draftEnabled).append('|').append(highlightedMateId)
                .append('|').append(lastStatus).append(':').append(lastStatusError)
                .append(':').append(lastStatusDetail);
        for (final DraftEndpoint ep : DRAFT_ENDPOINTS) {
            sb.append(';').append(ep.bodyId()).append(':').append(ep.label())
                    .append(':').append(ep.endpoint().geom().fingerprint())
                    .append(':').append(ep.endpoint().save());
        }
        sb.append('#').append(AssemblyMateClientState.signature());
        return sb.toString();
    }
}
