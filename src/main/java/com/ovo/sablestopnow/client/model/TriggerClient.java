package com.ovo.sablestopnow.client.model;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidClientState;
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
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.UUID;

/**
 * **功能触发点**的运行期逻辑（客户端）：
 * <ul>
 *   <li>每 tick 用玩家眼睛射线求交触发点的圆：命中且在**可触及范围**内 ⇒ 记为激活；</li>
 *   <li>渲染：编辑模式（模型模式）下把当前维度的触发点都画出来（白色，便于编辑）；
 *       正常游戏里**只有激活的那一个**画——带"自动展开"动画；</li>
 *   <li>准星旁浮现对应功能提示（目前只有"坐下"）。</li>
 * </ul>
 */
@EventBusSubscriber(modid = SablestopNow.MOD_ID, value = Dist.CLIENT)
public final class TriggerClient {

    private TriggerClient() {
    }

    /** 激活的触发点（null = 视线没穿过任何触发圆）。 */
    @Nullable
    private static UUID activeId;
    /** 激活开始的时间（毫秒），用于展开动画。 */
    private static long activeSince;

    /** 展开动画时长（毫秒）。 */
    private static final long EXPAND_MS = 260L;

    @Nullable
    public static UUID activeId() {
        return activeId;
    }

    /** 0..1 的展开进度（没激活时 0）。 */
    public static double expandProgress() {
        if (activeId == null) {
            return 0.0;
        }
        final double t = (System.currentTimeMillis() - activeSince) / (double) EXPAND_MS;
        final double c = Math.max(0.0, Math.min(1.0, t));
        // ease-out cubic：展开快、收尾慢
        return 1.0 - Math.pow(1.0 - c, 3.0);
    }

    // ================================================================
    // 每 tick：视线检测
    // ================================================================

    @SubscribeEvent
    public static void onClientTick(final ClientTickEvent.Post event) {
        final Minecraft mc = Minecraft.getInstance();
        final LocalPlayer player = mc.player;
        final Level level = mc.level;
        if (player == null || level == null) {
            activeId = null;
            return;
        }
        // 可触及范围：取原版方块交互距离（默认 4.5 格；创造/属性加成会变）
        final double reach = player.blockInteractionRange();
        final Vec3 eye = player.getEyePosition(1.0f);
        final Vec3 look = player.getLookAngle();
        UUID best = null;
        double bestT = Double.MAX_VALUE;
        for (final Solid solid : SolidClientState.current(level)) {
            final Solid.Shape.TriggerPoint tp = solid.trigger();
            if (tp == null) {
                continue;
            }
            final ClientSubLevel sub = BoxPick.sub(level, solid.body());
            if (sub == null || sub.renderPose() == null) {
                continue;
            }
            final Pose3dc pose = sub.renderPose();
            final Vec3 center = toWorld(pose, tp.ox(), tp.oy(), tp.oz());
            if (player.position().distanceTo(center) > reach + tp.radius()) {
                continue; // 太远，根本够不到
            }
            final Vector3d n = pose.orientation().transform(
                    new Vector3d(tp.nx(), tp.ny(), tp.nz()), new Vector3d());
            final double denom = look.x * n.x + look.y * n.y + look.z * n.z;
            if (Math.abs(denom) < 1.0e-6) {
                continue;
            }
            final double t = ((center.x - eye.x) * n.x + (center.y - eye.y) * n.y
                    + (center.z - eye.z) * n.z) / denom;
            if (t <= 0.0 || t >= bestT) {
                continue;
            }
            final Vec3 hit = eye.add(look.scale(t));
            // 圆内判定（用世界点与圆心在世界平面上的距离）
            final double d = hit.distanceTo(center);
            if (d > tp.radius()) {
                continue;
            }
            // 命中的点也必须在可触及范围内（射线可能穿到很远的圆上）
            if (player.position().distanceTo(center) > reach) {
                continue;
            }
            bestT = t;
            best = solid.id();
        }
        if (best == null) {
            activeId = null;
        } else if (!best.equals(activeId)) {
            activeId = best;
            activeSince = System.currentTimeMillis();
        }
        // 右键：命中触发点 ⇒ 请求服务端执行它的功能（坐下）。
        // 边沿检测（按下那一帧发一次），且编辑模式/打开界面时不触发。
        final boolean useDown = mc.options.keyUse.isDown();
        final boolean useEdge = useDown && !useWasDown;
        useWasDown = useDown;
        if (useEdge && activeId != null && mc.screen == null && !ModelMode.isOn()) {
            com.ovo.sablestopnow.network.TriggerNetworking.send(activeId);
        }
    }

    /** 上一帧右键是否按下（边沿检测用）。 */
    private static boolean useWasDown;

    private static Vec3 toWorld(final Pose3dc pose, final double x, final double y,
                                final double z) {
        final Vector3d w = pose.transformPosition(new Vector3d(x, y, z), new Vector3d());
        return new Vec3(w.x, w.y, w.z);
    }

    // ================================================================
    // 世界渲染
    // ================================================================

    @SubscribeEvent
    public static void onRenderLevel(final RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES) {
            return;
        }
        final Minecraft mc = Minecraft.getInstance();
        final Level level = mc.level;
        if (level == null) {
            return;
        }
        final Vec3 cam = event.getCamera().getPosition();
        final PoseStack pose = event.getPoseStack();
        final var buffers = mc.renderBuffers().bufferSource();
        final VertexConsumer vc = buffers.getBuffer(net.minecraft.client.renderer.RenderType.lines());
        final boolean editing = ModelMode.isOn();
        final double anim = expandProgress();
        for (final Solid solid : SolidClientState.current(level)) {
            final Solid.Shape.TriggerPoint tp = solid.trigger();
            if (tp == null) {
                continue;
            }
            final boolean active = solid.id().equals(activeId);
            // 编辑时全画（白色、静态）；正常游玩只画激活的那一个（带动画）
            if (!editing && !active) {
                continue;
            }
            final ClientSubLevel sub = BoxPick.sub(level, solid.body());
            if (sub == null || sub.renderPose() == null) {
                continue;
            }
            final Pose3dc rp = sub.renderPose();
            // 展开动画：从 0.35 半径长到 1.0
            final double grow = active ? 0.35 + 0.65 * anim : 1.0;
            final double r = Math.max(0.02, tp.radius() * grow);
            final int a = active ? (int) (80 + 175 * anim) : 200;
            drawCircle(vc, pose, cam, rp, tp, r, 1.0f, 1.0f, 1.0f, a);
            // 中心点：三向小十字
            drawCross(vc, pose, cam, rp, tp, 0.12, 1.0f, 1.0f, 1.0f, a);
        }
        // 编辑时：**已落下但还没创建**的触发点也画白色圆
        //（否则点击落下后画面上什么都没有，玩家会以为落点失败）
        if (editing) {
            final double[] pp = ModelUi.triggerPlacedPoint();
            final double[] pn = ModelUi.triggerPlacedNormal();
            final UUID pb = ModelUi.triggerPlacedBody();
            if (pp != null && pn != null && pb != null) {
                final ClientSubLevel sub = BoxPick.sub(level, pb);
                if (sub != null && sub.renderPose() != null) {
                    final Solid.Shape.TriggerPoint tmp = new Solid.Shape.TriggerPoint(
                            pp[0], pp[1], pp[2], pn[0], pn[1], pn[2],
                            ModelUi.triggerPlacedRadius(),
                            Solid.Shape.TriggerPoint.ACTION_SIT, null, -1);
                    drawCircle(vc, pose, cam, sub.renderPose(), tmp, tmp.radius(),
                            1.0f, 1.0f, 1.0f, 230);
                    drawCross(vc, pose, cam, sub.renderPose(), tmp, 0.12,
                            1.0f, 1.0f, 1.0f, 230);
                }
            }
        }
        buffers.endBatch(net.minecraft.client.renderer.RenderType.lines());
    }

    private static void drawCircle(final VertexConsumer vc, final PoseStack pose,
                                   final Vec3 cam, final Pose3dc rp,
                                   final Solid.Shape.TriggerPoint tp, final double r,
                                   final float red, final float green, final float blue,
                                   final int alpha) {
        final Vector3d n = new Vector3d(tp.nx(), tp.ny(), tp.nz());
        Vector3d u = n.cross(new Vector3d(0, 1, 0), new Vector3d());
        if (u.lengthSquared() < 1.0e-9) {
            u = n.cross(new Vector3d(1, 0, 0), new Vector3d());
        }
        u.normalize();
        final Vector3d v = n.cross(u, new Vector3d()).normalize();
        final int segs = 64;
        for (int i = 0; i < segs; i++) {
            final double a0 = Math.PI * 2.0 * i / segs;
            final double a1 = Math.PI * 2.0 * (i + 1) / segs;
            final Vec3 p0 = toWorld(rp, tp.ox() + u.x * Math.cos(a0) * r + v.x * Math.sin(a0) * r,
                    tp.oy() + u.y * Math.cos(a0) * r + v.y * Math.sin(a0) * r,
                    tp.oz() + u.z * Math.cos(a0) * r + v.z * Math.sin(a0) * r);
            final Vec3 p1 = toWorld(rp, tp.ox() + u.x * Math.cos(a1) * r + v.x * Math.sin(a1) * r,
                    tp.oy() + u.y * Math.cos(a1) * r + v.y * Math.sin(a1) * r,
                    tp.oz() + u.z * Math.cos(a1) * r + v.z * Math.sin(a1) * r);
            addLine(vc, pose, cam, p0, p1, red, green, blue, alpha);
        }
    }

    private static void drawCross(final VertexConsumer vc, final PoseStack pose,
                                  final Vec3 cam, final Pose3dc rp,
                                  final Solid.Shape.TriggerPoint tp, final double t,
                                  final float red, final float green, final float blue,
                                  final int alpha) {
        final Vec3 c = toWorld(rp, tp.ox(), tp.oy(), tp.oz());
        final Vector3d n = rp.orientation().transform(
                new Vector3d(tp.nx(), tp.ny(), tp.nz()), new Vector3d());
        final Vec3 nn = new Vec3(n.x, n.y, n.z);
        addLine(vc, pose, cam, c.add(nn.scale(-t)), c.add(nn.scale(t)), red, green, blue, alpha);
        final Vec3 u = new Vec3(0, 1, 0).cross(nn);
        if (u.lengthSqr() < 1.0e-9) {
            return;
        }
        final Vec3 uu = u.normalize().scale(t);
        final Vec3 vv = nn.cross(uu).normalize().scale(t);
        addLine(vc, pose, cam, c.subtract(uu), c.add(uu), red, green, blue, alpha);
        addLine(vc, pose, cam, c.subtract(vv), c.add(vv), red, green, blue, alpha);
    }

    private static void addLine(final VertexConsumer vc, final PoseStack pose, final Vec3 cam,
                                final Vec3 a, final Vec3 b,
                                final float red, final float green, final float blue,
                                final int alpha) {
        final float nx = (float) (b.x - a.x);
        final float ny = (float) (b.y - a.y);
        final float nz = (float) (b.z - a.z);
        final float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len < 1.0e-6f) {
            return;
        }
        vc.addVertex(pose.last(), (float) (a.x - cam.x), (float) (a.y - cam.y), (float) (a.z - cam.z))
                .setColor(red, green, blue, alpha / 255.0f)
                .setNormal(pose.last(), nx / len, ny / len, nz / len);
        vc.addVertex(pose.last(), (float) (b.x - cam.x), (float) (b.y - cam.y), (float) (b.z - cam.z))
                .setColor(red, green, blue, alpha / 255.0f)
                .setNormal(pose.last(), nx / len, ny / len, nz / len);
    }

    // ================================================================
    // 准星提示
    // ================================================================

    @SubscribeEvent
    public static void onRenderGui(final RenderGuiEvent.Post event) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || activeId == null || mc.screen != null) {
            return;
        }
        final Level level = mc.level;
        if (level == null) {
            return;
        }
        final Solid solid = findTrigger(level, activeId);
        final Solid.Shape.TriggerPoint tp = solid == null ? null : solid.trigger();
        if (tp == null) {
            return;
        }
        final Component label = Component.translatable(
                tp.isSit() ? "model.trigger.func.sit" : "model.trigger.func.sit");
        final int w = event.getGuiGraphics().guiWidth();
        final int h = event.getGuiGraphics().guiHeight();
        final int color = 0xFFFFFFFF;
        event.getGuiGraphics().drawString(mc.font, label,
                w / 2 + 12, h / 2 - 10, color, true);
        event.getGuiGraphics().drawString(mc.font,
                Component.translatable("model.trigger.hint_gaze"),
                w / 2 + 12, h / 2 + 1, 0xFFB9C0EE, true);
    }

    @Nullable
    private static Solid findTrigger(final Level level, final UUID id) {
        for (final Solid solid : SolidClientState.current(level)) {
            if (solid.id().equals(id)) {
                return solid;
            }
        }
        return null;
    }
}
