package com.ovo.sablestopnow.client.part;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.client.ModRenderTypes;
import com.ovo.sablestopnow.client.model.ModelMode;
import com.ovo.sablestopnow.geom.ModelPick;
import com.ovo.sablestopnow.part.AssemblyMate;
import com.ovo.sablestopnow.part.AssemblyMateClientState;
import com.ovo.sablestopnow.part.AssemblyMateSolver;
import com.ovo.sablestopnow.part.MateEndpoint;
import com.ovo.sablestopnow.part.MateGeom;
import com.ovo.sablestopnow.part.PartClientState;
import com.ovo.sablestopnow.part.PartInstance;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Vector3d;

import java.util.List;
import java.util.UUID;

/**
 * 新配合的 3D 线框高亮（P5）：悬停黄、已选青、列表中定位的配合金色/红失效。
 *
 * <p>坐标空间与草图/模型高亮一致：body plot 局部 → body renderPose → 世界 → 减相机。
 */
@EventBusSubscriber(modid = SablestopNow.MOD_ID, value = Dist.CLIENT)
public final class AssemblyMateRenderer {

    private static final float[] HOVER = {1.0f, 0.92f, 0.35f};
    private static final float[] SELECTED = {0.20f, 0.95f, 1.0f};
    private static final float[] LOCATED = {1.0f, 0.65f, 0.15f};
    private static final float[] INVALID = {1.0f, 0.25f, 0.20f};
    private static final float[] DISABLED = {0.55f, 0.62f, 0.78f};

    private AssemblyMateRenderer() {
    }

    @SubscribeEvent
    public static void onRenderLevel(final RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            return;
        }
        final Minecraft mc = Minecraft.getInstance();
        if (!ModelMode.isOn() || mc.level == null || mc.player == null
                || ClientPartEditContext.isPartSpace()) {
            return;
        }
        final GeomPick.Hit hover = GeomPick.hover();
        final UUID highlighted = AssemblyMateUi.highlightedMateId();
        if (!AssemblyMateUi.active() && hover == null && highlighted == null) {
            return;
        }
        final Camera camera = event.getCamera();
        if (!camera.isInitialized()) {
            return;
        }
        try {
            final Vec3 cameraPos = camera.getPosition();
            final PoseStack.Pose pose = event.getPoseStack().last();
            final MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
            final VertexConsumer vc = buffers.getBuffer(ModRenderTypes.SKETCH_LINES_FLAT);
            int drawn = 0;
            if (AssemblyMateUi.active()) {
                for (final AssemblyMateUi.DraftEndpoint ep : AssemblyMateUi.selectedEndpoints()) {
                    drawn += drawEndpoint(vc, pose, cameraPos, ep.bodyId(), ep.endpoint(),
                            SELECTED);
                }
            }
            if (highlighted != null) {
                final AssemblyMate mate = AssemblyMateClientState.byId(
                        mc.level.dimension().location(), highlighted);
                if (mate != null) {
                    final AssemblyMateSolver.Status status = AssemblyMateSolver.status(mate,
                            PartClientState.instancesOfBody(
                                    mc.level.dimension().location(), mate.bodyId()));
                    final float[] color = switch (status) {
                        case ACTIVE -> LOCATED;
                        case DISABLED -> DISABLED;
                        default -> INVALID;
                    };
                    drawn += drawEndpoint(vc, pose, cameraPos, mate.bodyId(), mate.a(), color);
                    drawn += drawEndpoint(vc, pose, cameraPos, mate.bodyId(), mate.b(), color);
                }
            }
            if (hover != null) {
                drawn += drawEndpoint(vc, pose, cameraPos, hover.bodyId(), hover.endpoint(),
                        HOVER);
            }
            if (drawn > 0) {
                buffers.endBatch(ModRenderTypes.SKETCH_LINES_FLAT);
            }
        } catch (final Throwable t) {
            SablestopNow.LOGGER.error("assembly mate renderer failed", t);
        }
    }

    private static int drawEndpoint(final VertexConsumer vc, final PoseStack.Pose pose,
                                    final Vec3 cameraPos, final UUID bodyId,
                                    final MateEndpoint endpoint, final float[] color) {
        if (endpoint == null || bodyId == null) {
            return 0;
        }
        final var sub = ModelPick.byId(bodyId);
        if (sub == null) {
            return 0;
        }
        final Pose3dc bodyPose = ModelPick.poseOf(sub);
        if (bodyPose == null) {
            return 0;
        }
        MateGeom geom;
        if (endpoint.isPart()) {
            final Minecraft mc = Minecraft.getInstance();
            if (mc.level == null) {
                return 0;
            }
            final PartInstance inst = PartClientState.instance(
                    mc.level.dimension().location(), endpoint.part().instanceId());
            if (inst == null) {
                return 0;
            }
            geom = endpoint.part().geom().apply(inst.transform());
        } else {
            geom = endpoint.body().geom();
        }
        return drawGeom(vc, pose, cameraPos, bodyPose, geom, color);
    }

    private static int drawGeom(final VertexConsumer vc, final PoseStack.Pose pose,
                                final Vec3 cameraPos, final Pose3dc bodyPose,
                                final MateGeom geom, final float[] color) {
        final Vector3d origin = geom.origin();
        final Vector3d dir = geom.direction();
        final Vector3d u = geom.perpendicular();
        final Vector3d v = new Vector3d(dir).cross(u).normalize();
        int lines = 0;
        switch (geom.kind()) {
            case POINT -> {
                final double s = 0.07;
                lines += line(vc, pose, cameraPos, bodyPose,
                        origin.sub(u.mul(s, new Vector3d())), origin.fma(s, u, new Vector3d()), color);
                lines += line(vc, pose, cameraPos, bodyPose,
                        origin.sub(v.mul(s, new Vector3d())), origin.fma(s, v, new Vector3d()), color);
                lines += line(vc, pose, cameraPos, bodyPose,
                        origin.fma(-s, dir, new Vector3d()), origin.fma(s, dir, new Vector3d()), color);
            }
            case LINE -> {
                final double len = geom.length() > 1.0e-6 ? geom.length() : 1.0;
                lines += line(vc, pose, cameraPos, bodyPose,
                        origin.fma(-len * 0.5, dir, new Vector3d()),
                        origin.fma(len * 0.5, dir, new Vector3d()), color);
            }
            case PLANE -> {
                final double half = Math.max(0.25, geom.length() > 1.0e-6 ? geom.length() : 0.5);
                final Vector3d a = origin.fma(-half, u, new Vector3d()).fma(-half, v, new Vector3d());
                final Vector3d b = origin.fma(half, u, new Vector3d()).fma(-half, v, new Vector3d());
                final Vector3d c = origin.fma(half, u, new Vector3d()).fma(half, v, new Vector3d());
                final Vector3d d = origin.fma(-half, u, new Vector3d()).fma(half, v, new Vector3d());
                lines += line(vc, pose, cameraPos, bodyPose, a, b, color);
                lines += line(vc, pose, cameraPos, bodyPose, b, c, color);
                lines += line(vc, pose, cameraPos, bodyPose, c, d, color);
                lines += line(vc, pose, cameraPos, bodyPose, d, a, color);
                lines += line(vc, pose, cameraPos, bodyPose, origin,
                        origin.fma(half * 0.6, dir, new Vector3d()), color);
            }
            case CIRCLE -> {
                lines += circle(vc, pose, cameraPos, bodyPose, origin, u, v,
                        geom.radius(), color);
                lines += line(vc, pose, cameraPos, bodyPose, origin,
                        origin.fma(0.35, dir, new Vector3d()), color);
            }
            case CYLINDER_AXIS -> {
                final double len = geom.length() > 1.0e-6 ? geom.length() : 1.0;
                lines += line(vc, pose, cameraPos, bodyPose,
                        origin.fma(-len * 0.5, dir, new Vector3d()),
                        origin.fma(len * 0.5, dir, new Vector3d()), color);
                lines += circle(vc, pose, cameraPos, bodyPose, origin, u, v,
                        geom.radius(), color);
            }
        }
        return lines;
    }

    private static int circle(final VertexConsumer vc, final PoseStack.Pose pose,
                              final Vec3 cameraPos, final Pose3dc bodyPose,
                              final Vector3d center, final Vector3d u, final Vector3d v,
                              final double radius, final float[] color) {
        final int segments = 32;
        Vector3d prev = null;
        int lines = 0;
        for (int i = 0; i <= segments; i++) {
            final double a = Math.PI * 2.0 * i / segments;
            final Vector3d p = new Vector3d(center)
                    .fma(Math.cos(a) * radius, u).fma(Math.sin(a) * radius, v);
            if (prev != null) {
                lines += line(vc, pose, cameraPos, bodyPose, prev, p, color);
            }
            prev = p;
        }
        return lines;
    }

    private static int line(final VertexConsumer vc, final PoseStack.Pose pose,
                            final Vec3 cameraPos, final Pose3dc bodyPose,
                            final Vector3d aLocal, final Vector3d bLocal, final float[] color) {
        final Vector3d a = rel(cameraPos, bodyPose, aLocal);
        final Vector3d b = rel(cameraPos, bodyPose, bLocal);
        vc.addVertex(pose, (float) a.x, (float) a.y, (float) a.z)
                .setColor(color[0], color[1], color[2], 1.0f)
                .setNormal(pose, 0.0f, 1.0f, 0.0f);
        vc.addVertex(pose, (float) b.x, (float) b.y, (float) b.z)
                .setColor(color[0], color[1], color[2], 1.0f)
                .setNormal(pose, 0.0f, 1.0f, 0.0f);
        return 1;
    }

    private static Vector3d rel(final Vec3 cameraPos, final Pose3dc bodyPose,
                                final Vector3d local) {
        final Vector3d world = bodyPose.transformPosition(local, new Vector3d());
        return world.sub(cameraPos.x, cameraPos.y, cameraPos.z);
    }
}
