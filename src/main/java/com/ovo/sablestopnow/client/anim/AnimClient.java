package com.ovo.sablestopnow.client.anim;

import com.ovo.sablestopnow.anim.Animation;
import com.ovo.sablestopnow.anim.AnimationClientState;
import com.ovo.sablestopnow.anim.AnimationInput;
import com.ovo.sablestopnow.anim.AnimationMath;
import com.ovo.sablestopnow.anim.AnimationMode;
import com.ovo.sablestopnow.anim.AnimationNetworking;
import com.ovo.sablestopnow.anim.ModelGroups;
import com.ovo.sablestopnow.client.model.BoxPick;
import com.ovo.sablestopnow.client.model.FeatureHover;
import com.ovo.sablestopnow.client.model.ModelMode;
import com.ovo.sablestopnow.client.model.TriggerClient;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidClientState;
import com.ovo.sablestopnow.sketch.SolidMesh;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4d;
import org.joml.Vector3d;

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

    /** 鼠标上/下累计多少度 = 0→1（灵敏度会缩放，手感可后续调）。 */
    private static final double DRAG_DEGREES_FULL = 180.0;

    private record Active(UUID id, int component, Vector3d local, double distance) {
    }

    @Nullable
    private static Active active;
    private static boolean dragging;
    @Nullable
    private static UUID dragId;
    private static int dragComponent = -1;
    @Nullable
    private static Vector3d dragGrab;
    private static double dragStartT;
    private static double dragDeg;
    private static long lastAnalogSent;

    private AnimClient() {
    }

    public static boolean dragging() {
        return dragging;
    }

    @Nullable
    public static UUID activeId() {
        return active == null ? null : active.id();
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
        final List<Animation> animations = AnimationClientState.current();
        if (animations.isEmpty()) {
            return null;
        }
        final Vec3 eye = player.getEyePosition(1.0f);
        final Vec3 look = player.getLookAngle();
        final double reach = player.blockInteractionRange();
        // 从树的**最下面**一个开始找（Q6：最靠下的可手动输入动画优先）
        for (int i = animations.size() - 1; i >= 0; i--) {
            final Animation animation = animations.get(i);
            if (!animation.valid() || animation.input() != AnimationInput.MANUAL
                    || animation.groups().isEmpty()) {
                continue;
            }
            final List<Solid.Placed> placed = SolidClientState.placedOfBody(level, animation.body());
            if (placed.isEmpty()) {
                continue;
            }
            final ModelGroups.Body groups = ModelGroups.cached(placed);
            final int[] match = groups.match(animation.groups());
            boolean any = false;
            boolean missing = false;
            for (final int c : match) {
                if (c < 0) {
                    missing = true;
                } else {
                    any = true;
                }
            }
            if (missing || !any) {
                continue;
            }
            final Matrix4d m = animation.matrixAt(AnimationClientState.t(animation.id()));
            final Matrix4d inv = AnimationMath.isIdentity(m, 1.0e-9)
                    ? new Matrix4d() : new Matrix4d(m).invert();
            // ⚠ 正常游玩时眼睛/视线是**世界坐标**，而 placed 几何与动画矩阵都在
            // plot 局部空间（Sable 子结构绕原点几百万格）。必须先过 renderPose 的
            // 逆变换回到 plot，再进动画的 M⁻¹；只做 M⁻¹ 在模型视图里碰巧能用
            // （模型相机本身就在 plot 空间），进世界后永远打不中。
            final ClientSubLevel sub = BoxPick.sub(level, animation.body());
            if (sub == null || sub.renderPose() == null) {
                continue;
            }
            final Pose3dc pose = sub.renderPose();
            final Vec3 eyePlot = pose.transformPositionInverse(eye);
            final Vec3 dirPlot = pose.transformNormalInverse(look).normalize();
            final Vector3d localEye = inv.transformPosition(
                    new Vector3d(eyePlot.x, eyePlot.y, eyePlot.z));
            final Vector3d localDir = inv.transformDirection(
                    new Vector3d(dirPlot.x, dirPlot.y, dirPlot.z)).normalize();
            final boolean[] allowed = new boolean[groups.componentCount()];
            for (final int c : match) {
                if (c >= 0 && c < allowed.length) {
                    allowed[c] = rayAabb(localEye, localDir, groups.components().get(c).bbox(), reach);
                }
            }
            Active best = null;
            for (final Solid.Placed p : placed) {
                final Active hit = testPlaced(animation.id(), p, groups, allowed, localEye,
                        localDir, reach);
                if (hit != null && (best == null || hit.distance() < best.distance())) {
                    best = hit;
                }
            }
            if (best != null) {
                return best;
            }
        }
        return null;
    }

    @Nullable
    private static Active testPlaced(final UUID animationId, final Solid.Placed placed,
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
        return bestPoint == null ? null : new Active(animationId, bestComp, bestPoint, best);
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
                    AnimationNetworking.sendAction(animation.id(), AnimationNetworking.ACT_PULSE, 0);
                    yield true;
                }
                case TOGGLE -> {
                    AnimationNetworking.sendAction(animation.id(), AnimationNetworking.ACT_TOGGLE, 0);
                    yield true;
                }
                case ANALOG -> {
                    startDrag(animation.id(), current.component(), current.local());
                    yield true;
                }
            };
        }
        if (action == 0 && dragging) {
            endDrag();
            return true;
        }
        return false;
    }

    private static void startDrag(final UUID id, final int component, final Vector3d local) {
        dragging = true;
        dragId = id;
        dragComponent = component;
        dragGrab = new Vector3d(local);
        dragStartT = AnimationClientState.t(id);
        dragDeg = 0.0;
        lastAnalogSent = 0L;
    }

    private static void endDrag() {
        if (dragging && dragId != null) {
            final double t = AnimationMath.clamp01(dragStartT + dragDeg / DRAG_DEGREES_FULL);
            AnimationNetworking.sendAction(dragId, AnimationNetworking.ACT_ANALOG, t);
            AnimationClientState.previewT(dragId, t);
        }
        dragging = false;
        dragId = null;
        dragComponent = -1;
        dragGrab = null;
    }

    /** 鼠标视角：拖拽期间吞掉并累计（每帧，由 turnPlayer 注入调用）。 */
    public static boolean handleLook(final double yaw, final double pitch) {
        if (!dragging) {
            return false;
        }
        // 屏幕坐标向下为正；抬头（负 pitch）应当增大 t
        dragDeg += -pitch;
        return true;
    }

    private static void tickDrag(final Minecraft mc, final LocalPlayer player) {
        if (dragId == null) {
            dragging = false;
            return;
        }
        final double t = AnimationMath.clamp01(dragStartT + dragDeg / DRAG_DEGREES_FULL);
        AnimationClientState.previewT(dragId, t);
        final long now = mc.level == null ? 0L : mc.level.getGameTime();
        if (now - lastAnalogSent >= 2L) {
            lastAnalogSent = now;
            AnimationNetworking.sendAction(dragId, AnimationNetworking.ACT_ANALOG, t);
        }
        // WASD 改义为旋转视角 + 冻结玩家移动（设计文档 Q4-b）
        final int yawDir = (mc.options.keyRight.isDown() ? 1 : 0) - (mc.options.keyLeft.isDown() ? 1 : 0);
        final int pitchDir = (mc.options.keyDown.isDown() ? 1 : 0) - (mc.options.keyUp.isDown() ? 1 : 0);
        if (yawDir != 0 || pitchDir != 0) {
            player.turn(yawDir * 4.0, pitchDir * 3.0);
        }
        player.input.forwardImpulse = 0.0f;
        player.input.leftImpulse = 0.0f;
        player.input.jumping = false;
        player.input.shiftKeyDown = false;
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
        final UUID id = dragging ? dragId : current.id();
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
