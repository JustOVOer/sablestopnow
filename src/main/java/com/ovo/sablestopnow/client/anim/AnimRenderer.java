package com.ovo.sablestopnow.client.anim;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.ovo.sablestopnow.anim.Animation;
import com.ovo.sablestopnow.anim.AnimationClientState;
import com.ovo.sablestopnow.anim.ModelGroups;
import com.ovo.sablestopnow.client.model.BoxPick;
import com.ovo.sablestopnow.client.model.FeatureHover;
import com.ovo.sablestopnow.client.model.ModelMode;
import com.ovo.sablestopnow.client.part.ClientPartInstances;
import com.ovo.sablestopnow.part.PartClientState;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidClientState;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4d;
import org.joml.Vector3d;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 动画编辑器的世界层辅助显示：
 * <ul>
 *   <li>物体坐标系 gizmo（X 红 / Y 绿 / Z 蓝）；</li>
 *   <li>状态2 的线框幽灵（t=1，只画选中的组）；</li>
 *   <li>“点面定轴”时，鼠标下那个面的边线高亮。</li>
 * </ul>
 *
 * <p>只在模型视图 + 正在编辑动画时画；正常游玩不增加任何渲染。
 */
@EventBusSubscriber(modid = com.ovo.sablestopnow.SablestopNow.MOD_ID, value = Dist.CLIENT)
public final class AnimRenderer {

    private AnimRenderer() {
    }

    @SubscribeEvent
    public static void onRenderLevel(final RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            return;
        }
        final Minecraft mc = Minecraft.getInstance();
        final Level level = mc.level;
        if (level == null) {
            return;
        }
        final Vec3 cam = event.getCamera().getPosition();
        final PoseStack.Pose ps = event.getPoseStack().last();
        final var buffers = mc.renderBuffers().bufferSource();
        final VertexConsumer vc = buffers.getBuffer(RenderType.lines());
        boolean drew = false;

        if (ModelMode.isOn()) {
            if (AnimUi.isEditing()) {
                final UUID body = AnimUi.editedBody();
                final Pose3dc pose = poseForPart(level, body);
                if (body != null && pose != null) {
                    drawGizmo(vc, ps, cam, pose);
                    drawSelectedGroups(vc, ps, cam, pose, level, body);
                    drawState2Ghost(vc, ps, cam, pose, level, body);
                    drawHoveredFace(vc, ps, cam, body);
                    drew = true;
                }
            }
        } else {
            // 正常游玩：高亮命中的可手动动画 + 拖拽轨迹
            final UUID active = AnimClient.activeId();
            final UUID activeInstance = AnimClient.activeInstanceId();
            if (active != null && activeInstance != null) {
                drew |= drawActiveHighlight(vc, ps, cam, level, activeInstance, active,
                        AnimClient.activeComponent());
            }
            if (AnimClient.dragging() && AnimClient.dragId() != null
                    && AnimClient.dragInstanceId() != null) {
                drew |= drawDragTrajectory(vc, ps, cam, level, AnimClient.dragInstanceId(),
                        AnimClient.dragPartId(), AnimClient.dragId(),
                        AnimClient.dragComponent(), AnimClient.dragGrab());
            }
        }
        if (drew) {
            buffers.endBatch(RenderType.lines());
        }
    }

    // ================================================================

    private static boolean drawActiveHighlight(final VertexConsumer vc, final PoseStack.Pose ps,
                                               final Vec3 cam, final Level level,
                                               final UUID instanceId, final UUID animationId,
                                               final int component) {
        final Animation animation = AnimationClientState.byId(animationId);
        if (animation == null || component < 0) {
            return false;
        }
        final Pose3dc pose = poseForInstance(level, instanceId);
        if (pose == null) {
            return false;
        }
        final PartInstance instance = PartClientState.instance(
                level.dimension().location(), instanceId);
        final UUID partId = instance != null ? instance.partId() : animation.body();
        final Matrix4d m = AnimationRenderSource.componentMatrix(
                instanceId, partId, component, animationId,
                AnimationClientState.t(instanceId, animationId));
        if (m == null) {
            return false;
        }
        final ModelGroups.Body groups = ModelGroups.cached(
                SolidClientState.placedOfPart(level, partId));
        for (final Solid.Placed placed : SolidClientState.placedOfPart(level, partId)) {
            final List<Vector3d[]> edges = placed.edges();
            if (edges == null) {
                continue;
            }
            for (int i = 0; i < edges.size(); i++) {
                if (groups.componentOfEdge(placed, i) != component) {
                    continue;
                }
                final Vector3d[] seg = edges.get(i);
                if (seg == null || seg.length < 2) {
                    continue;
                }
                final Vec3 a = world(cam, pose, m.transformPosition(new Vector3d(seg[0])));
                final Vec3 b = world(cam, pose, m.transformPosition(new Vector3d(seg[1])));
                line(vc, ps, a, b, 1.0f, 0.95f, 0.45f, 230);
            }
        }
        return true;
    }

    private static boolean drawDragTrajectory(final VertexConsumer vc, final PoseStack.Pose ps,
                                              final Vec3 cam, final Level level,
                                              final UUID instanceId, final UUID partId,
                                              final UUID animationId, final int component,
                                              final Vector3d grab) {
        if (grab == null) {
            return false;
        }
        final Animation animation = AnimationClientState.byId(animationId);
        if (animation == null) {
            return false;
        }
        final Pose3dc pose = poseForInstance(level, instanceId);
        if (pose == null) {
            return false;
        }
        final PartInstance inst = PartClientState.instance(
                level.dimension().location(), instanceId);
        final UUID resolvedPart = inst != null ? inst.partId()
                : (partId != null ? partId : animation.body());
        Vec3 previous = null;
        for (int i = 0; i <= 32; i++) {
            final double t = i / 32.0;
            final Matrix4d m = AnimationRenderSource.componentMatrix(
                    instanceId, resolvedPart, component, animationId, t);
            if (m == null) {
                continue;
            }
            final Vec3 p = world(cam, pose,
                    m.transformPosition(new Vector3d(grab)));
            if (previous != null) {
                line(vc, ps, previous, p, 1.0f, 1.0f, 1.0f, 170);
            }
            previous = p;
        }
        final Matrix4d currentM = AnimationRenderSource.componentMatrix(
                instanceId, resolvedPart, component, animationId,
                AnimationClientState.t(instanceId, animationId));
        if (currentM == null) {
            return true;
        }
        final Vec3 current = world(cam, pose,
                currentM.transformPosition(new Vector3d(grab)));
        final double d = 0.06;
        line(vc, ps, current.add(-d, 0, 0), current.add(d, 0, 0), 1.0f, 1.0f, 0.2f, 255);
        line(vc, ps, current.add(0, -d, 0), current.add(0, d, 0), 1.0f, 1.0f, 0.2f, 255);
        line(vc, ps, current.add(0, 0, -d), current.add(0, 0, d), 1.0f, 1.0f, 0.2f, 255);
        return true;
    }

    // ================================================================

    private static void drawGizmo(final VertexConsumer vc, final PoseStack.Pose ps, final Vec3 cam,
                                  final Pose3dc pose) {
        final double[] originArr = AnimUi.gizmoOrigin();
        final double[] frame = AnimUi.gizmoFrame();
        final Vector3d origin = new Vector3d(originArr[0], originArr[1], originArr[2]);
        final float[] colors = {1.0f, 0.35f, 0.35f, 0.35f, 1.0f, 0.4f, 0.4f, 0.55f, 1.0f};
        for (int axis = 0; axis < 3; axis++) {
            final Vector3d dir = new Vector3d(frame[axis * 3], frame[axis * 3 + 1],
                    frame[axis * 3 + 2]);
            if (dir.lengthSquared() < 1.0e-12) {
                continue;
            }
            dir.normalize().mul(0.9);
            final Vec3 a = world(cam, pose, origin);
            final Vec3 b = world(cam, pose, new Vector3d(origin).add(dir));
            line(vc, ps, a, b, colors[axis * 3], colors[axis * 3 + 1], colors[axis * 3 + 2],
                    255);
        }
    }

    /** 模型视图：把选中的模型组描成青色线框（预览时跟着当前姿态走）。 */
    private static void drawSelectedGroups(final VertexConsumer vc, final PoseStack.Pose ps,
                                           final Vec3 cam, final Pose3dc pose,
                                           final Level level, final UUID body) {
        final Map<Integer, Matrix4d> cache = new HashMap<>();
        for (final Solid.Placed placed : SolidClientState.placedOfPart(level, body)) {
            final List<Vector3d[]> edges = placed.edges();
            if (edges == null) {
                continue;
            }
            for (int i = 0; i < edges.size(); i++) {
                final int component = AnimUi.componentOfEdge(placed, i);
                if (!AnimUi.isComponentSelected(component)) {
                    continue;
                }
                Matrix4d m = cache.get(component);
                if (m == null && !cache.containsKey(component)) {
                    m = AnimUi.previewMatrix(body, component);
                    cache.put(component, m);
                }
                final Vector3d[] seg = edges.get(i);
                if (seg == null || seg.length < 2) {
                    continue;
                }
                final Vector3d a = m == null ? seg[0] : m.transformPosition(new Vector3d(seg[0]));
                final Vector3d b = m == null ? seg[1] : m.transformPosition(new Vector3d(seg[1]));
                line(vc, ps, world(cam, pose, a), world(cam, pose, b),
                        0.30f, 0.90f, 1.0f, 220);
            }
        }
    }

    private static void drawState2Ghost(final VertexConsumer vc, final PoseStack.Pose ps,
                                        final Vec3 cam, final Pose3dc pose, final Level level,
                                        final UUID body) {
        // 状态2 的线框是“目标姿态”的参照，进入编辑就该一直可见；
        // 预览=1 时它与实体网格重合，但线框仍能描出轮廓，不做隐藏。
        final Map<Integer, Matrix4d> cache = new HashMap<>();
        for (final Solid.Placed placed : SolidClientState.placedOfPart(level, body)) {
            final List<Vector3d[]> edges = placed.edges();
            if (edges == null) {
                continue;
            }
            for (int i = 0; i < edges.size(); i++) {
                final int component = AnimUi.componentOfEdge(placed, i);
                if (component < 0) {
                    continue;
                }
                Matrix4d m = cache.get(component);
                if (m == null && !cache.containsKey(component)) {
                    m = AnimUi.state2Matrix(body, component);
                    cache.put(component, m);
                }
                if (m == null) {
                    continue;
                }
                final Vector3d[] seg = edges.get(i);
                if (seg == null || seg.length < 2) {
                    continue;
                }
                final Vec3 a = world(cam, pose, m.transformPosition(new Vector3d(seg[0])));
                final Vec3 b = world(cam, pose, m.transformPosition(new Vector3d(seg[1])));
                line(vc, ps, a, b, 0.55f, 0.85f, 1.0f, 160);
            }
        }
    }

    private static void drawHoveredFace(final VertexConsumer vc, final PoseStack.Pose ps,
                                        final Vec3 cam, final UUID body) {
        final FeatureHover.Hit hit = FeatureHover.get();
        if (hit == null || hit.kind() != FeatureHover.Kind.FACE) {
            return;
        }
        if ((hit.body() == null || !hit.body().equals(body))
                && (hit.partId() == null || !hit.partId().equals(body))) {
            return;
        }
        for (final Vec3[] seg : hit.worldSegs()) {
            if (seg == null || seg.length < 2) {
                continue;
            }
            line(vc, ps, seg[0].subtract(cam), seg[1].subtract(cam),
                    1.0f, 0.8f, 0.2f, 230);
        }
    }

    // ================================================================

    @org.jetbrains.annotations.Nullable
    private static Pose3dc poseForInstance(final Level level, final UUID instanceId) {
        final PartInstance instance = PartClientState.instance(
                level.dimension().location(), instanceId);
        if (instance != null) {
            final ClientSubLevel sub = BoxPick.sub(level, instance.bodyId());
            if (sub == null || sub.renderPose() == null) {
                return null;
            }
            return ClientPartInstances.pose(sub.renderPose(), instance);
        }
        // 旧单实例兜底：instanceId 曾经等于 body id。
        final ClientSubLevel sub = BoxPick.sub(level, instanceId);
        return sub == null ? null : sub.renderPose();
    }

    /** 模型编辑模式（定义局部预览）：取该定义在当前维度的实例位姿。 */
    @org.jetbrains.annotations.Nullable
    private static Pose3dc poseForPart(final Level level, final UUID partId) {
        if (partId == null) {
            return null;
        }
        // P3 零件编辑空间：定义几何以恒等位姿画在原点，没有真实实例/结构。
        if (com.ovo.sablestopnow.client.part.ClientPartEditContext.isPartSpace()
                && partId.equals(com.ovo.sablestopnow.client.part.ClientPartEditContext
                        .activeDefinition())) {
            return com.ovo.sablestopnow.client.SketchClient.poseForRenderBody(null);
        }
        final UUID activeInstance =
                com.ovo.sablestopnow.client.part.ClientPartEditContext.activeInstance();
        final var instances = PartClientState.instancesOfPart(
                level.dimension().location(), partId);
        // 优先当前激活实例（从树/视图点选的那个实例），否则第一个可见实例。
        PartInstance chosen = null;
        for (final PartInstance instance : instances) {
            if (activeInstance != null && activeInstance.equals(instance.id())
                    && instance.visible()) {
                chosen = instance;
                break;
            }
            if (chosen == null && instance.visible()) {
                chosen = instance;
            }
        }
        if (chosen != null) {
            final ClientSubLevel sub = BoxPick.sub(level, chosen.bodyId());
            if (sub != null && sub.renderPose() != null) {
                return ClientPartInstances.pose(sub.renderPose(), chosen);
            }
        }
        for (final PartInstance instance : instances) {
            if (!instance.visible()) {
                continue;
            }
            final ClientSubLevel sub = BoxPick.sub(level, instance.bodyId());
            if (sub != null && sub.renderPose() != null) {
                return ClientPartInstances.pose(sub.renderPose(), instance);
            }
        }
        // 尚未收到实例同步/旧数据兜底
        final ClientSubLevel sub = BoxPick.sub(level, partId);
        return sub == null ? null : sub.renderPose();
    }

    private static Vec3 world(final Vec3 cam, final Pose3dc pose, final Vector3d local) {
        final Vector3d p = pose.transformPosition(local, new Vector3d());
        return new Vec3(p.x - cam.x, p.y - cam.y, p.z - cam.z);
    }

    private static void line(final VertexConsumer vc, final PoseStack.Pose ps,
                             final Vec3 a, final Vec3 b, final float r, final float g,
                             final float bl, final int alpha) {
        final Vec3 d = b.subtract(a);
        final double len = d.length();
        if (len < 1.0e-9) {
            return;
        }
        final float nx = (float) (d.x / len);
        final float ny = (float) (d.y / len);
        final float nz = (float) (d.z / len);
        vc.addVertex(ps, (float) a.x, (float) a.y, (float) a.z)
                .setColor(r, g, bl, alpha / 255.0f)
                .setNormal(ps, nx, ny, nz);
        vc.addVertex(ps, (float) b.x, (float) b.y, (float) b.z)
                .setColor(r, g, bl, alpha / 255.0f)
                .setNormal(ps, nx, ny, nz);
    }
}
