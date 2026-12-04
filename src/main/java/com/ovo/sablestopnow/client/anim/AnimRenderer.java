package com.ovo.sablestopnow.client.anim;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.ovo.sablestopnow.client.model.BoxPick;
import com.ovo.sablestopnow.client.model.FeatureHover;
import com.ovo.sablestopnow.client.model.ModelMode;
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
        if (!ModelMode.isOn() || !AnimUi.isEditing()) {
            return;
        }
        final Minecraft mc = Minecraft.getInstance();
        final Level level = mc.level;
        final UUID body = AnimUi.editedBody();
        if (level == null || body == null) {
            return;
        }
        final ClientSubLevel sub = BoxPick.sub(level, body);
        if (sub == null || sub.renderPose() == null) {
            return;
        }
        final Pose3dc pose = sub.renderPose();
        final Vec3 cam = event.getCamera().getPosition();
        final PoseStack.Pose ps = event.getPoseStack().last();
        final var buffers = mc.renderBuffers().bufferSource();
        final VertexConsumer vc = buffers.getBuffer(RenderType.lines());

        drawGizmo(vc, ps, cam, pose);
        drawState2Ghost(vc, ps, cam, pose, level, body);
        drawHoveredFace(vc, ps, cam, body);

        buffers.endBatch(RenderType.lines());
    }

    // ================================================================

    private static void drawGizmo(final VertexConsumer vc, final PoseStack.Pose ps, final Vec3 cam,
                                  final Pose3dc pose) {
        final double[] pivot = AnimUi.pivot();
        final double[] frame = AnimUi.frame();
        final Vector3d origin = new Vector3d(pivot[0], pivot[1], pivot[2]);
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

    private static void drawState2Ghost(final VertexConsumer vc, final PoseStack.Pose ps,
                                        final Vec3 cam, final Pose3dc pose, final Level level,
                                        final UUID body) {
        // 滑块已经在状态2时，实际渲染就是目标姿态；再画一份线框只会 z-fighting
        if (AnimUi.previewT() >= 0.999) {
            return;
        }
        final Map<Integer, Matrix4d> cache = new HashMap<>();
        for (final Solid.Placed placed : SolidClientState.placedOfBody(level, body)) {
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
        if (hit == null || hit.kind() != FeatureHover.Kind.FACE
                || hit.body() == null || !hit.body().equals(body)) {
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
