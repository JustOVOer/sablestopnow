package com.ovo.sablestopnow.client.part;

import com.ovo.sablestopnow.client.gui.lib.Button;
import com.ovo.sablestopnow.client.gui.lib.Checkbox;
import com.ovo.sablestopnow.client.gui.lib.Container;
import com.ovo.sablestopnow.client.gui.lib.Label;
import com.ovo.sablestopnow.client.gui.lib.Layouts;
import com.ovo.sablestopnow.client.gui.lib.Separator;
import com.ovo.sablestopnow.client.gui.lib.TextField;
import com.ovo.sablestopnow.client.gui.lib.Widget;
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
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 装配体 tab 的新配合 UI 与选点流程（P5，§6.4）。
 *
 * <p>流程：点击配合类型 → 左栏显示参数/元素过滤 → 模型上依次选两端（不同实例，
 * 其中一端可为所在结构面）→ 调整参数 → “应用”。第一次应用创建，后续改参数再按
 * “应用”更新同一配合；首次应用后保持编辑态，直到取消或切换类型。
 */
public final class AssemblyMateUi {

    /** 已选端点（带所属 body 与显示标签）。 */
    public record DraftEndpoint(UUID bodyId, MateEndpoint endpoint, String label) {
    }

    private static boolean active;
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

    @Nullable
    public static AssemblyMateKind draftKind() {
        return draftKind;
    }

    @Nullable
    public static UUID highlightedMateId() {
        return highlightedMateId;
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

    public static void begin(final AssemblyMateKind kind) {
        final UUID body = ModelMode.selectedModel();
        if (kind == null || body == null) {
            setStatus("part.mate.error.body_missing", true, "");
            ModelUi.forceRefreshLeft();
            return;
        }
        if (active && kind == draftKind && body.equals(draftBodyId) && !DRAFT_ENDPOINTS.isEmpty()) {
            // 同类型再次点击不丢已选端点；给出当前步骤提示。
            setStatus(DRAFT_ENDPOINTS.size() < 2 ? "part.mate.pick_next"
                    : "part.mate.ready_apply", false, "");
            return;
        }
        active = true;
        draftKind = kind;
        draftBodyId = body;
        DRAFT_ENDPOINTS.clear();
        editingMateId = null;
        draftFlip = false;
        draftEnabled = true;
        draftValue = defaultText(kind);
        highlightedMateId = null;
        if (ModelMode.isOn()) {
            ModelMode.setTool(ModelTools.MATE_PICK);
        }
        setStatus("part.mate.pick_first", false, "");
        ModelUi.forceRefreshLeft();
        ModelUi.forceRefreshTree();
    }

    public static void edit(final AssemblyMate mate) {
        if (mate == null) {
            return;
        }
        AssemblyUi.openMates();
        active = true;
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
        ModelUi.forceRefreshLeft();
        ModelUi.forceRefreshTree();
    }

    public static void resetPicks() {
        DRAFT_ENDPOINTS.clear();
        setStatus(draftKind == null ? "part.mate.select_kind" : "part.mate.pick_first", false, "");
        ModelUi.forceRefreshLeft();
    }

    public static void cancel() {
        final boolean had = active || ModelTools.MATE_PICK.equals(ModelMode.tool());
        resetSilent();
        if (had && ModelTools.MATE_PICK.equals(ModelMode.tool())) {
            ModelMode.setTool(ModelTools.NONE);
        }
        ModelUi.forceRefreshLeft();
        ModelUi.forceRefreshTree();
    }

    /** 关闭模型模式 / 切换上下文时清空状态，不主动改工具。 */
    public static void resetSilent() {
        active = false;
        draftKind = null;
        draftBodyId = null;
        DRAFT_ENDPOINTS.clear();
        editingMateId = null;
        draftFlip = false;
        draftEnabled = true;
        highlightedMateId = null;
        GeomPick.clear();
    }

    /** 离开装配体 tab 时取消选点（避免在别的 tab 拦截模型点击）。 */
    public static void cancelIfLeavingAssembly() {
        if (active) {
            cancel();
        }
    }

    // ============ 每帧拾取 / 点击 ============

    public static void tick(final Minecraft mc) {
        if (mc != null && mc.level != null) {
            final String sig = AssemblyMateClientState.signature();
            if (!sig.equals(lastClientSignature)) {
                lastClientSignature = sig;
                ModelUi.forceRefreshLeft();
                ModelUi.forceRefreshTree();
            }
        }
        if (!active || draftKind == null || draftBodyId == null) {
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
        if (first != null) {
            GeomPick.update(mc, draftBodyId, draftKind, first.geom().kind(),
                    first.isPart() ? first.part().instanceId() : null, first.isBody());
        } else {
            GeomPick.update(mc, draftBodyId, draftKind, null, null, false);
        }
    }

    /** true 表示本次点击被配合选点消费。 */
    public static boolean onWorldClick() {
        if (!active || draftKind == null || draftBodyId == null) {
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
        final String validate = validateEndpoint(endpoint, DRAFT_ENDPOINTS.isEmpty()
                ? null : DRAFT_ENDPOINTS.get(0).endpoint());
        if (validate != null) {
            setStatus(validate, true, "");
            ModelUi.forceRefreshLeft();
            return true;
        }
        DRAFT_ENDPOINTS.add(new DraftEndpoint(hit.bodyId(), endpoint, hit.label()));
        setStatus(DRAFT_ENDPOINTS.size() < 2 ? "part.mate.pick_second" : "part.mate.ready_apply",
                false, "");
        ModelUi.forceRefreshLeft();
        return true;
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
        if (!AssemblyMateSolver.compatible(draftKind, first.geom().kind(),
                endpoint.geom().kind())) {
            return "part.mate.error.unsupported";
        }
        return null;
    }

    // ============ 应用 / 反馈 ============

    public static void apply() {
        if (!active || draftKind == null || draftBodyId == null || DRAFT_ENDPOINTS.size() < 2) {
            setStatus("part.mate.error.need_two", true, "");
            ModelUi.forceRefreshLeft();
            return;
        }
        double value = 0.0;
        if (draftKind.needsValue()) {
            try {
                value = Double.parseDouble(draftValue == null ? "" : draftValue.trim());
            } catch (final RuntimeException ignored) {
                value = Double.NaN;
            }
            if (!Double.isFinite(value) || value < 0.0
                    || (draftKind == AssemblyMateKind.ANGLE && value > 180.0)) {
                setStatus("part.mate.error.value", true, "");
                ModelUi.forceRefreshLeft();
                return;
            }
        }
        final UUID id = editingMateId != null ? editingMateId : UUID.randomUUID();
        editingMateId = id;
        final AssemblyMate existing = AssemblyMateClientState.byId(
                dim(), id);
        final String name = existing == null ? "" : existing.name();
        final AssemblyMate mate = new AssemblyMate(id, draftBodyId, draftKind,
                DRAFT_ENDPOINTS.get(0).endpoint(), DRAFT_ENDPOINTS.get(1).endpoint(),
                value, draftFlip, draftEnabled, true, name);
        setStatus("part.mate.sending", false, "");
        AssemblyMateNetworking.sendApply(mate);
        ModelUi.forceRefreshLeft();
    }

    /** 由客户端反馈包反射调用。 */
    public static void onFeedback(final String key, final boolean error, final String detail) {
        lastStatus = key == null ? "" : key;
        lastStatusError = error;
        lastStatusDetail = detail == null ? "" : detail;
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
        body.add(new Label(Component.translatable("part.mate.filter_hint"))
                .color(0xFFB9C0EE).overflow(Label.Overflow.WRAP));
        final AssemblyMateKind[] kinds = AssemblyMateKind.values();
        for (int i = 0; i < kinds.length; i += 2) {
            final Container row = new Container();
            row.layout = Layouts.hbox(2, 2);
            row.prefH = 13;
            for (int k = i; k < Math.min(i + 2, kinds.length); k++) {
                final AssemblyMateKind kind = kinds[k];
                final Button btn = new Button(Component.translatable(kind.labelKey()),
                        () -> begin(kind));
                btn.toggled = active && kind == draftKind && bodyId.equals(draftBodyId);
                btn.width(Widget.FILL);
                row.add(btn);
            }
            body.add(row);
        }
        if (active && bodyId.equals(draftBodyId) && draftKind != null) {
            body.add(new Label(() -> Component.translatable("part.mate.current",
                    Component.translatable(draftKind.labelKey()))).color(0xFFFFCC55));
            for (int i = 0; i < DRAFT_ENDPOINTS.size(); i++) {
                final int index = i + 1;
                final DraftEndpoint ep = DRAFT_ENDPOINTS.get(i);
                body.add(new Label(() -> Component.translatable("part.mate.picked_row",
                        index, ep.label())).color(0xFF7CE7FF).overflow(Label.Overflow.WRAP));
            }
            if (DRAFT_ENDPOINTS.isEmpty()) {
                body.add(new Label(Component.translatable("part.mate.pick_first"))
                        .color(0xFFB9C0EE));
            } else if (DRAFT_ENDPOINTS.size() == 1) {
                body.add(new Label(Component.translatable("part.mate.pick_second"))
                        .color(0xFFB9C0EE));
            } else {
                body.add(new Label(Component.translatable("part.mate.ready_apply"))
                        .color(0xFF88DD99));
            }
            if (draftKind.needsValue()) {
                final String key = draftKind == AssemblyMateKind.ANGLE
                        ? "part.mate.value.angle" : "part.mate.value.distance";
                body.add(new Label(Component.translatable(key)).color(0xFF8FA0D8));
                final TextField field = new TextField(draftValue);
                field.maxLength(24);
                field.numeric();
                field.placeholder(key);
                field.changed(v -> draftValue = v);
                body.add(field);
            }
            body.add(new Checkbox(() -> draftFlip, on -> {
                draftFlip = on;
            }, () -> Component.translatable("part.mate.flip")));
            final Button apply = new Button(Component.translatable("part.mate.apply"),
                    AssemblyMateUi::apply);
            apply.enabled = DRAFT_ENDPOINTS.size() == 2;
            apply.width(Widget.FILL);
            body.add(apply);
            body.add(new Button(Component.translatable("part.mate.reset_picks"),
                    AssemblyMateUi::resetPicks).width(Widget.FILL));
            body.add(new Button(Component.translatable("part.mate.cancel"),
                    AssemblyMateUi::cancel).width(Widget.FILL));
        }
        if (!lastStatus.isEmpty()) {
            final Component status = Component.translatable(lastStatus);
            final Component full = lastStatusDetail == null || lastStatusDetail.isEmpty()
                    ? status : status.copy().append(Component.literal(" · " + lastStatusDetail));
            body.add(new Label(() -> full)
                    .color(lastStatusError ? 0xFFFF6655 : 0xFF88DD99)
                    .overflow(Label.Overflow.WRAP));
        }
        buildMateList(body, bodyId);
    }

    private static void buildMateList(final Container body, final UUID bodyId) {
        final Minecraft mc = Minecraft.getInstance();
        final Level level = mc == null ? null : mc.level;
        if (level == null) {
            return;
        }
        final ResourceLocation dim = level.dimension().location();
        final List<AssemblyMate> mates = AssemblyMateClientState.ofBody(dim, bodyId);
        body.add(new Separator());
        body.add(new Label(Component.translatable("part.mate.list")).color(0xFF8FA0D8));
        if (mates.isEmpty()) {
            body.add(new Label(Component.translatable("part.mate.list_empty"))
                    .color(0xFF8FA0D8));
            return;
        }
        final List<PartInstance> instances = PartClientState.instancesOfBody(dim, bodyId);
        for (final AssemblyMate mate : mates) {
            final AssemblyMateSolver.Status status = AssemblyMateSolver.status(mate, instances);
            final String valueText = mate.kind().needsValue()
                    ? " " + fmt(mate.value()) : "";
            final Component line = Component.translatable(mate.kind().labelKey())
                    .copy().append(Component.literal(" · " + shortId(mate.id()) + valueText
                            + (mate.flip() ? " · ⇄" : "")));
            final Label row = new Label(() -> line.copy().append(Component.literal(" · "))
                    .append(Component.translatable(statusKey(status))));
            row.color(status == AssemblyMateSolver.Status.ACTIVE ? 0xFFCFD8FF
                    : status == AssemblyMateSolver.Status.DISABLED
                    ? 0xFF8FA0D8 : 0xFFFF6655);
            row.overflow(Label.Overflow.WRAP);
            body.add(row);
            final Container actions = new Container();
            actions.layout = Layouts.hbox(2, 2);
            actions.prefH = 13;
            final Button edit = new Button(Component.translatable("part.mate.edit"),
                    () -> edit(mate));
            edit.width(Widget.FILL);
            final Button toggle = new Button(Component.translatable(
                    mate.enabled() ? "part.mate.disable" : "part.mate.enable"), () -> {
                setStatus("part.mate.sending", false, "");
                AssemblyMateNetworking.sendSetEnabled(mate.id(), mate.bodyId(), !mate.enabled());
                ModelUi.forceRefreshLeft();
            });
            toggle.width(Widget.FILL);
            actions.add(edit, toggle);
            body.add(actions);
            final Container actions2 = new Container();
            actions2.layout = Layouts.hbox(2, 2);
            actions2.prefH = 13;
            final Button locate = new Button(Component.translatable("part.mate.locate"), () -> {
                highlightedMateId = mate.id();
                ModelMode.selectModel(mate.bodyId());
                if (ModelMode.isOn()) {
                    ModelCamera.focus(mate.bodyId());
                }
                ModelUi.forceRefreshLeft();
                ModelUi.forceRefreshTree();
            });
            locate.width(Widget.FILL);
            final Button delete = new Button(Component.translatable("part.mate.delete"), () -> {
                if (mate.id().equals(editingMateId)) {
                    resetSilent();
                    if (ModelTools.MATE_PICK.equals(ModelMode.tool())) {
                        ModelMode.setTool(ModelTools.NONE);
                    }
                }
                AssemblyMateNetworking.sendDelete(mate.id(), mate.bodyId());
                ModelUi.forceRefreshLeft();
            });
            delete.width(Widget.FILL);
            actions2.add(locate, delete);
            body.add(actions2);
        }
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

    private static String fmt(final double v) {
        if (Math.abs(v - Math.rint(v)) < 1.0e-9) {
            return String.valueOf((long) Math.rint(v));
        }
        return String.format(Locale.ROOT, "%.4f", v);
    }

    public static String signature() {
        final StringBuilder sb = new StringBuilder();
        sb.append(active).append('|').append(draftKind).append('|').append(draftBodyId)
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
