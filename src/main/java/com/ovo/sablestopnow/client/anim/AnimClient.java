package com.ovo.sablestopnow.client.anim;

import com.ovo.sablestopnow.anim.Animation;
import com.ovo.sablestopnow.anim.AnimationClientState;
import com.ovo.sablestopnow.anim.AnimationInput;
import com.ovo.sablestopnow.anim.AnimationMath;
import com.ovo.sablestopnow.anim.AnimationMode;
import com.ovo.sablestopnow.anim.AnimationNetworking;
import com.ovo.sablestopnow.anim.ModelGroups;
import com.ovo.sablestopnow.client.gui.lib.Ui;
import com.ovo.sablestopnow.client.model.BoxPick;
import com.ovo.sablestopnow.client.model.FeatureHover;
import com.ovo.sablestopnow.client.model.ModelMode;
import com.ovo.sablestopnow.client.model.TriggerClient;
import com.ovo.sablestopnow.client.part.ClientPartInstances;
import com.ovo.sablestopnow.part.PartClientState;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidClientState;
import com.ovo.sablestopnow.sketch.SolidMesh;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.Input;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector4f;

import java.util.List;
import java.util.UUID;

/**
 * 手动交互（设计文档 P3）：
 * <ul>
 *   <li>正常游玩时，视线命中**可手动输入**的动画 → 高亮该模型组 + 准星旁显示类型；</li>
 *   <li>右键：脉冲/切换发一条动作；模拟进入拖拽；</li>
 *   <li>模拟拖拽：鼠标视角锁死（由 {@code MouseHandler.turnPlayer} 转发到这里），
 *       鼠标上下累计角度 → t；WASD 改义为旋转视角、玩家不移动；</li>
 *   <li>轨迹与黄点由 {@link AnimRenderer} 画。</li>
 * </ul>
 *
 * <p>优先级：触发点（坐下）优先；模型视图内不响应（那是编辑）。
 */
@EventBusSubscriber(modid = com.ovo.sablestopnow.SablestopNow.MOD_ID, value = Dist.CLIENT)
public final class AnimClient {

    /** 屏幕轨迹采样数（按下右键时一次性算好）。 */
    private record Active(UUID instanceId, UUID partId, UUID id, int component,
                          Vector3d local, double distance) {
    }

    @Nullable
    private static Active active;
    private static boolean dragging;
    @Nullable
    private static UUID dragInstanceId;
    @Nullable
    private static UUID dragPartId;
    @Nullable
    private static UUID dragId;
    private static int dragComponent = -1;
    @Nullable
    private static Vector3d dragGrab;
    private static double dragT;
    private static long lastAnalogSent;
    /** 按下右键瞬间的屏幕轨迹采样（参考相机固定为按下时的那一帧）。 */
    private static final int DRAG_SAMPLES = 64;
    private static double[] dragScreenX = new double[0];
    private static double[] dragScreenY = new double[0];
    private static double[] dragSampleT = new double[0];
    private static int dragGuiW;
    private static int dragGuiH;
    @Nullable
    private static Matrix4f dragView;
    @Nullable
    private static Matrix4f dragProj;
    /** 上一次写进日志的命中（id:分量），避免每 tick 刷屏。 */
    @Nullable
    private static String lastPickLog;

    private AnimClient() {
    }

    public static boolean dragging() {
        return dragging;
    }

    @Nullable
    public static UUID activeId() {
        return active == null ? null : active.id();
    }

    @Nullable
    public static UUID activeInstanceId() {
        return active == null ? null : active.instanceId();
    }

    public static int activeComponent() {
        return active == null ? -1 : active.component();
    }

    @Nullable
    public static Vector3d dragGrab() {
        return dragGrab == null ? null : new Vector3d(dragGrab);
    }

    @Nullable
    public static UUID dragId() {
        return dragId;
    }

    @Nullable
    public static UUID dragInstanceId() {
        return dragInstanceId;
    }

    @Nullable
    public static UUID dragPartId() {
        return dragPartId;
    }

    /** 拖拽抓取点所在分量（渲染轨迹时要用复合矩阵）。 */
    public static int dragComponent() {
        return dragComponent;
    }

    // ================================================================
    // 每 tick：视线检测 / 拖拽推进
    // ================================================================

    @SubscribeEvent
    public static void onClientTick(final ClientTickEvent.Post event) {
        final Minecraft mc = Minecraft.getInstance();
        final LocalPlayer player = mc.player;
        final Level level = mc.level;
        if (player == null || level == null || ModelMode.isOn() || mc.screen != null) {
            if (!dragging) {
                active = null;
            }
            return;
        }
        if (TriggerClient.activeId() != null) {
            // 触发点优先：不让动画抢右键/提示
            if (!dragging) {
                active = null;
            }
            return;
        }
        if (!dragging) {
            active = findActive(mc, player, level);
        } else {
            tickDrag(mc, player);
        }
    }

    @Nullable
    private static Active findActive(final Minecraft mc, final LocalPlayer player, final Level level) {
        final Vec3 eye = player.getEyePosition(1.0f);
        final Vec3 look = player.getLookAngle();
        final double reach = player.blockInteractionRange();
        final var container = dev.ryanhcode.sable.api.sublevel.SubLevelContainer.getContainer(level);
        if (!(container instanceof final dev.ryanhcode.sable.api.sublevel.ClientSubLevelContainer c)) {
            return null;
        }
        for (final ClientSubLevel sub : c.getAllSubLevels()) {
            if (sub.isRemoved() || sub.renderPose() == null) {
                continue;
            }
            for (final PartInstance instance
                    : ClientPartInstances.renderableOfBody(level, sub.getUniqueId())) {
                final List<Animation> animations = AnimationClientState.ofPart(instance.partId());
                if (animations.isEmpty()) {
                    continue;
                }
                final List<Solid.Placed> placed =
                        SolidClientState.placedOfPart(level, instance.partId());
                if (placed.isEmpty()) {
                    continue;
                }
                final ModelGroups.Body groups = ModelGroups.cached(placed);
                final Pose3dc pose = ClientPartInstances.pose(sub.renderPose(), instance);
                final Vec3 eyePlot = pose.transformPositionInverse(eye);
                final Vec3 dirPlot = pose.transformNormalInverse(look).normalize();
                // 从树的最下面一个开始找（最靠下的可手动输入动画优先）
                for (int i = animations.size() - 1; i >= 0; i--) {
                    final Animation animation = animations.get(i);
                    if (!animation.valid() || animation.input() != AnimationInput.MANUAL
                            || animation.groups().isEmpty()) {
                        continue;
                    }
                    final int[] match = groups.match(animation.groups());
                    boolean any = false;
                    boolean missing = false;
                    for (final int cc : match) {
                        if (cc < 0) {
                            missing = true;
                        } else {
                            any = true;
                        }
                    }
                    if (missing || !any) {
                        continue;
                    }
                    Active best = null;
                    for (final int component : match) {
                        if (component < 0 || component >= groups.componentCount()) {
                            continue;
                        }
                        final Matrix4d cm = AnimationRenderSource.componentMatrix(
                                instance.id(), instance.partId(), component, null, 0.0);
                        if (cm == null) {
                            continue;
                        }
                        final Matrix4d inv = AnimationMath.isIdentity(cm, 1.0e-9)
                                ? new Matrix4d() : new Matrix4d(cm).invert();
                        final Vector3d localEye = inv.transformPosition(
                                new Vector3d(eyePlot.x, eyePlot.y, eyePlot.z));
                        final Vector3d localDir = inv.transformDirection(
                                new Vector3d(dirPlot.x, dirPlot.y, dirPlot.z)).normalize();
                        if (!rayAabb(localEye, localDir,
                                groups.components().get(component).bbox(), reach)) {
                            continue;
                        }
                        final boolean[] allowed = new boolean[groups.componentCount()];
                        allowed[component] = true;
                        for (final Solid.Placed p : placed) {
                            final Active hit = testPlaced(instance, animation.id(), p, groups,
                                    allowed, localEye, localDir, reach);
                            if (hit != null
                                    && (best == null || hit.distance() < best.distance())) {
                                best = hit;
                            }
                        }
                    }
                    if (best != null) {
                        return best;
                    }
                }
            }
        }
        return null;
    }

    @Nullable
    private static Active testPlaced(final PartInstance instance, final UUID animationId,
                                     final Solid.Placed placed,
                                     final ModelGroups.Body groups, final boolean[] allowed,
                                     final Vector3d eye, final Vector3d dir, final double maxT) {
        final SolidMesh.Mesh mesh = placed.mesh();
        if (mesh == null || mesh.isEmpty()) {
            return null;
        }
        final int[] idx = mesh.indices();
        final List<SolidMesh.Vertex> verts = mesh.vertices();
        double best = maxT;
        int bestComp = -1;
        Vector3d bestPoint = null;
        int i = 0;
        int face = 0;
        while (i + 2 < idx.length) {
            final boolean quad = i + 5 < idx.length
                    && idx[i] == idx[i + 3] && idx[i + 2] == idx[i + 4];
            final int component = groups.componentOfFace(placed, face);
            if (component >= 0 && component < allowed.length && allowed[component]) {
                final Vector3d a = verts.get(idx[i]).position();
                final Vector3d b = verts.get(idx[i + 1]).position();
                final Vector3d c = verts.get(idx[i + 2]).position();
                final double t = rayTriangle(eye, dir, a, b, c);
                if (t > 0.0 && t < best) {
                    best = t;
                    bestComp = component;
                    bestPoint = new Vector3d(eye).fma(t, dir);
                }
                if (quad) {
                    final Vector3d d = verts.get(idx[i + 5]).position();
                    final double t2 = rayTriangle(eye, dir, a, c, d);
                    if (t2 > 0.0 && t2 < best) {
                        best = t2;
                        bestComp = component;
                        bestPoint = new Vector3d(eye).fma(t2, dir);
                    }
                }
            }
            i += quad ? 6 : 3;
            face++;
        }
        return bestPoint == null ? null
                : new Active(instance.id(), instance.partId(), animationId,
                        bestComp, bestPoint, best);
    }

    // ================================================================
    // 右键
    // ================================================================

    /**
     * 由 {@code MouseHandler.onPress} 调用。
     *
     * @return true = 吞掉这次右键（禁止原版使用物品）
     */
    public static boolean onPress(final int button, final int action) {
        if (button != 1 || ModelMode.isOn()) {
            return false;
        }
        if (action == 1) {
            if (TriggerClient.activeId() != null) {
                return false;
            }
            final Active current = active;
            if (current == null) {
                return false;
            }
            final Animation animation = AnimationClientState.byId(current.id());
            if (animation == null) {
                return false;
            }
            return switch (animation.mode()) {
                case PULSE -> {
                    AnimationNetworking.sendAction(current.instanceId(), animation.id(),
                            AnimationNetworking.ACT_PULSE, 0);
                    yield true;
                }
                case TOGGLE -> {
                    AnimationNetworking.sendAction(current.instanceId(), animation.id(),
                            AnimationNetworking.ACT_TOGGLE, 0);
                    yield true;
                }
                case ANALOG -> {
                    startDrag(current.instanceId(), current.partId(), animation.id(),
                            current.component(), current.local());
                    yield true;
                }
                // CC 任意模式只接受外设 setPose，右键不参与。
                case CC -> false;
            };
        }
        if (action == 0 && dragging) {
            endDrag();
            return true;
        }
        return false;
    }

    private static void startDrag(final UUID instanceId, final UUID partId, final UUID id,
                                  final int component, final Vector3d local) {
        dragging = true;
        dragInstanceId = instanceId;
        dragPartId = partId;
        dragId = id;
        dragComponent = component;
        dragGrab = new Vector3d(local);
        dragT = AnimationMath.clamp01(AnimationClientState.t(instanceId, id));
        lastAnalogSent = 0L;
        // 拖拽必须用**真实屏幕光标**：Minecraft 抓住鼠标时 xpos/ypos 被锁在
        // 窗口中心，屏幕轨迹映射会永远不动。释放光标后游戏继续跑，右键仍由
        // 本处理器接管；松开右键时再抓回。
        final Minecraft mc = Minecraft.getInstance();
        if (mc.mouseHandler != null) {
            mc.mouseHandler.releaseMouse();
        }
        buildDragTrajectory(mc, instanceId, id, local);
        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                "[anim-drag] start id={} t={} samples={}",
                id.toString().substring(0, 8), String.format(java.util.Locale.ROOT, "%.3f", dragT),
                dragScreenX.length);
    }

    private static void endDrag() {
        if (dragging && dragId != null && dragInstanceId != null) {
            AnimationNetworking.sendAction(dragInstanceId, dragId,
                    AnimationNetworking.ACT_ANALOG, dragT);
            AnimationClientState.previewT(dragInstanceId, dragId, dragT);
        }
        dragging = false;
        dragId = null;
        dragInstanceId = null;
        dragPartId = null;
        dragComponent = -1;
        dragGrab = null;
        dragView = null;
        dragProj = null;
        dragScreenX = new double[0];
        dragScreenY = new double[0];
        dragSampleT = new double[0];
        final Minecraft mc = Minecraft.getInstance();
        if (mc.mouseHandler != null && mc.screen == null) {
            mc.mouseHandler.grabMouse();
        }
    }

    /**
     * 鼠标只是“把抓取点拖到屏幕上的某个位置”，进度 t 由光标到轨迹的最近点反求。
     * 这样鼠标画圈，抓取点就沿白线画圈；映射参考的是**按下右键那一帧的相机**，
     * 后续 WASD 怎么转视角都不影响已经建立的屏幕轨迹。
     */
    private static void buildDragTrajectory(final Minecraft mc, final UUID instanceId,
                                            final UUID id, final Vector3d grab) {
        dragView = null;
        dragProj = null;
        dragScreenX = new double[0];
        dragScreenY = new double[0];
        dragSampleT = new double[0];
        final Level level = mc.level;
        final Animation animation = AnimationClientState.byId(id);
        if (level == null || animation == null) {
            return;
        }
        final PartInstance instance = PartClientState.instance(
                level.dimension().location(), instanceId);
        if (instance == null) {
            return;
        }
        final ClientSubLevel sub = BoxPick.sub(level, instance.bodyId());
        if (sub == null || sub.renderPose() == null) {
            return;
        }
        final Pose3dc pose = ClientPartInstances.pose(sub.renderPose(), instance);
        final Camera camera = mc.gameRenderer.getMainCamera();
        final Quaternionf rot = camera.rotation().conjugate(new Quaternionf());
        final Vec3 cp = camera.getPosition();
        dragView = new Matrix4f().rotate(rot)
                .translate((float) -cp.x, (float) -cp.y, (float) -cp.z);
        dragProj = new Matrix4f(mc.gameRenderer.getProjectionMatrix(mc.options.fov().get()));
        dragGuiW = Math.max(1, mc.getWindow().getGuiScaledWidth());
        dragGuiH = Math.max(1, mc.getWindow().getGuiScaledHeight());

        final double[] xs = new double[DRAG_SAMPLES + 1];
        final double[] ys = new double[DRAG_SAMPLES + 1];
        final double[] ts = new double[DRAG_SAMPLES + 1];
        for (int i = 0; i <= DRAG_SAMPLES; i++) {
            final double t = i / (double) DRAG_SAMPLES;
            final Vector3d local = animation.matrixAt(t)
                    .transformPosition(new Vector3d(grab));
            final Vector3d world = pose.transformPosition(local, new Vector3d());
            final Vector4f v = new Vector4f((float) world.x, (float) world.y,
                    (float) world.z, 1.0f);
            dragView.transform(v);
            dragProj.transform(v);
            if (v.w <= 1.0e-4f) {
                xs[i] = Double.NaN;
                ys[i] = Double.NaN;
            } else {
                xs[i] = (v.x / v.w * 0.5 + 0.5) * dragGuiW;
                ys[i] = (0.5 - v.y / v.w * 0.5) * dragGuiH;
            }
            ts[i] = t;
        }
        dragScreenX = xs;
        dragScreenY = ys;
        dragSampleT = ts;
    }

    /** 当前光标 → 轨迹最近点 → t（屏幕空间，固定参考相机）。 */
    private static void updateDragFromCursor(final Minecraft mc) {
        if (dragScreenX.length < 2 || dragView == null) {
            return;
        }
        Ui.refreshMouse();
        final double mx = Ui.mouseXd();
        final double my = Ui.mouseYd();
        double best = Double.MAX_VALUE;
        double bestT = dragT;
        for (int i = 0; i + 1 < dragScreenX.length; i++) {
            final double ax = dragScreenX[i];
            final double ay = dragScreenY[i];
            final double bx = dragScreenX[i + 1];
            final double by = dragScreenY[i + 1];
            if (Double.isNaN(ax) || Double.isNaN(ay)
                    || Double.isNaN(bx) || Double.isNaN(by)) {
                continue;
            }
            final double dx = bx - ax;
            final double dy = by - ay;
            final double len2 = dx * dx + dy * dy;
            final double f = len2 < 1.0e-9 ? 0.0
                    : Math.max(0.0, Math.min(1.0,
                            ((mx - ax) * dx + (my - ay) * dy) / len2));
            final double px = ax + dx * f;
            final double py = ay + dy * f;
            final double d2 = (mx - px) * (mx - px) + (my - py) * (my - py);
            if (d2 < best) {
                best = d2;
                bestT = dragSampleT[i] + (dragSampleT[i + 1] - dragSampleT[i]) * f;
            }
        }
        dragT = AnimationMath.clamp01(bestT);
    }

    /** 拖拽期间吞掉鼠标视角；进度由屏幕轨迹反求，不再累计 pitch。 */
    public static boolean handleLook(final double yaw, final double pitch) {
        return dragging;
    }

    private static void tickDrag(final Minecraft mc, final LocalPlayer player) {
        if (dragId == null) {
            dragging = false;
            return;
        }
        updateDragFromCursor(mc);
        if (dragInstanceId == null) {
            return;
        }
        AnimationClientState.previewT(dragInstanceId, dragId, dragT);
        final long now = mc.level == null ? 0L : mc.level.getGameTime();
        if (now - lastAnalogSent >= 2L) {
            lastAnalogSent = now;
            AnimationNetworking.sendAction(dragInstanceId, dragId,
                    AnimationNetworking.ACT_ANALOG, dragT);
        }
        // WASD 改义为旋转视角；玩家移动由 MovementInputUpdateEvent 冻结
        final int yawDir = (mc.options.keyRight.isDown() ? 1 : 0) - (mc.options.keyLeft.isDown() ? 1 : 0);
        final int pitchDir = (mc.options.keyDown.isDown() ? 1 : 0) - (mc.options.keyUp.isDown() ? 1 : 0);
        if (yawDir != 0 || pitchDir != 0) {
            player.turn(yawDir * 4.0, pitchDir * 3.0);
        }
    }

    /** 在 Input.tick() 之后、实体移动之前清零输入，真正冻结玩家。 */
    @SubscribeEvent
    public static void onMovementInput(final MovementInputUpdateEvent event) {
        if (!dragging || !(event.getEntity() instanceof LocalPlayer)) {
            return;
        }
        final LocalPlayer player = Minecraft.getInstance().player;
        if (player == null || event.getEntity() != player) {
            return;
        }
        final Input input = event.getInput();
        input.forwardImpulse = 0.0f;
        input.leftImpulse = 0.0f;
        input.up = false;
        input.down = false;
        input.left = false;
        input.right = false;
        input.jumping = false;
        input.shiftKeyDown = false;
    }

    // ================================================================
    // HUD
    // ================================================================

    @SubscribeEvent
    public static void onRenderGui(final RenderGuiEvent.Post event) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || ModelMode.isOn() || mc.screen != null) {
            return;
        }
        final Active current = active;
        if (current == null && !dragging) {
            return;
        }
        final UUID id = dragging ? dragId : (current == null ? null : current.id());
        final Animation animation = id == null ? null : AnimationClientState.byId(id);
        if (animation == null) {
            return;
        }
        final int w = event.getGuiGraphics().guiWidth();
        final int h = event.getGuiGraphics().guiHeight();
        event.getGuiGraphics().drawString(mc.font,
                Component.translatable("model.anim.hud." + animation.mode().id()),
                w / 2 + 12, h / 2 - 10, 0xFFFFFFFF, true);
        event.getGuiGraphics().drawString(mc.font,
                Component.translatable("model.anim.hud.hint." + animation.mode().id()),
                w / 2 + 12, h / 2 + 1, 0xFFB9C0EE, true);
    }

    // ================================================================
    // 射线
    // ================================================================

    private static boolean rayAabb(final Vector3d o, final Vector3d d, final double[] b,
                                   final double maxT) {
        double tmin = 0.0;
        double tmax = maxT;
        final double[] origin = {o.x, o.y, o.z};
        final double[] dir = {d.x, d.y, d.z};
        for (int axis = 0; axis < 3; axis++) {
            final double min = b[axis];
            final double max = b[axis + 3];
            if (Math.abs(dir[axis]) < 1.0e-12) {
                if (origin[axis] < min || origin[axis] > max) {
                    return false;
                }
            } else {
                double t1 = (min - origin[axis]) / dir[axis];
                double t2 = (max - origin[axis]) / dir[axis];
                if (t1 > t2) {
                    final double tmp = t1;
                    t1 = t2;
                    t2 = tmp;
                }
                tmin = Math.max(tmin, t1);
                tmax = Math.min(tmax, t2);
                if (tmin > tmax) {
                    return false;
                }
            }
        }
        return true;
    }

    private static double rayTriangle(final Vector3d o, final Vector3d d,
                                      final Vector3d a, final Vector3d b, final Vector3d c) {
        final Vector3d e1 = new Vector3d(b).sub(a);
        final Vector3d e2 = new Vector3d(c).sub(a);
        final Vector3d p = new Vector3d(d).cross(e2);
        final double det = e1.dot(p);
        if (Math.abs(det) < 1.0e-12) {
            return -1.0;
        }
        final double inv = 1.0 / det;
        final Vector3d t = new Vector3d(o).sub(a);
        final double u = t.dot(p) * inv;
        if (u < 0.0 || u > 1.0) {
            return -1.0;
        }
        final Vector3d q = new Vector3d(t).cross(e1);
        final double v = d.dot(q) * inv;
        if (v < 0.0 || u + v > 1.0) {
            return -1.0;
        }
        final double dist = e2.dot(q) * inv;
        return dist > 1.0e-6 ? dist : -1.0;
    }
}
