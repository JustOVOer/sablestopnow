package com.ovo.sablestopnow.client.part;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.client.ModRenderTypes;
import com.ovo.sablestopnow.client.model.FeatureHover;
import com.ovo.sablestopnow.client.model.ModelMode;
import com.ovo.sablestopnow.geom.BodyFaceRef;
import com.ovo.sablestopnow.geom.ModelPick;
import com.ovo.sablestopnow.part.AssemblyMate;
import com.ovo.sablestopnow.part.AssemblyMateClientState;
import com.ovo.sablestopnow.part.AssemblyMateSolver;
import com.ovo.sablestopnow.part.BodyGeomRef;
import com.ovo.sablestopnow.part.InstanceTransform;
import com.ovo.sablestopnow.part.MateEndpoint;
import com.ovo.sablestopnow.part.MateGeom;
import com.ovo.sablestopnow.part.MateGeomKind;
import com.ovo.sablestopnow.part.MateGeometryMath;
import com.ovo.sablestopnow.part.PartClientState;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.sketch.Features;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidClientState;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 配合元素高亮（P5）：直接高亮模型重建出来的真实面/棱/点。
 *
 * <p>渲染方式与模型界面原有的 {@code FeatureHover} 高亮保持一致：
 * 填充用 {@code SKETCH_GRID}，边界用 {@code SKETCH_LINES_ON_TOP} 的 {@code lineA}。
 * 由 {@code SketchRenderer} 在画完零件实体之后调用，保证高亮盖在模型面上而不被深度遮挡
 * （否则会出现“只有被结构方块挡住的部分才高亮”的错位，用户反馈 R5-3）。
 */
public final class AssemblyMateRenderer {

    // {r, g, b, a}
    private static final float[] HOVER_FILL = {1.00f, 0.72f, 0.18f, 0.46f};
    private static final float[] HOVER_LINE = {1.00f, 0.62f, 0.08f, 1.00f};
    private static final float[] SELECTED_FILL = {0.95f, 0.45f, 0.05f, 0.64f};
    private static final float[] SELECTED_LINE = {0.95f, 0.40f, 0.02f, 1.00f};
    private static final float[] LOCATED_FILL = {1.00f, 0.55f, 0.10f, 0.54f};
    private static final float[] LOCATED_LINE = {1.00f, 0.48f, 0.05f, 1.00f};
    private static final float[] INVALID_FILL = {0.95f, 0.18f, 0.15f, 0.50f};
    private static final float[] INVALID_LINE = {0.95f, 0.18f, 0.15f, 1.00f};
    private static final float[] DISABLED_FILL = {0.55f, 0.62f, 0.78f, 0.38f};
    private static final float[] DISABLED_LINE = {0.55f, 0.62f, 0.78f, 1.00f};
    private static final float[] MATE_HOVER_FILL = {1.00f, 0.62f, 0.12f, 0.24f};
    private static final float[] MATE_HOVER_LINE = {1.00f, 0.55f, 0.06f, 0.90f};

    private AssemblyMateRenderer() {
    }

    /** 由 {@code SketchRenderer} 在零件/其它叠加层画完后调用。 */
    public static void render(final PoseStack poseStack, final Vec3 cameraPos,
                              final Map<UUID, InstanceTransform> previews) {
        final Minecraft mc = Minecraft.getInstance();
        if (!ModelMode.isOn() || mc == null || mc.level == null || mc.player == null
                || ClientPartEditContext.isPartSpace() || poseStack == null
                || cameraPos == null) {
            return;
        }
        final GeomPick.Hit hover = GeomPick.hover();
        final UUID highlighted = AssemblyMateUi.highlightedMateId();
        final UUID hoveredMate = AssemblyMateUi.hoveredMateId();
        final boolean sourcePick = AssemblyUi.isSourcePickActive();
        if (!AssemblyMateUi.active() && hover == null && highlighted == null
                && hoveredMate == null && !sourcePick) {
            return;
        }
        ByteBufferBuilder fillBuilder = null;
        ByteBufferBuilder lineBuilder = null;
        try {
            fillBuilder = new ByteBufferBuilder(1 << 16);
            lineBuilder = new ByteBufferBuilder(1 << 16);
            final MultiBufferSource.BufferSource fillBuf =
                    MultiBufferSource.immediate(fillBuilder);
            final MultiBufferSource.BufferSource lineBuf =
                    MultiBufferSource.immediate(lineBuilder);
            final VertexConsumer fill = fillBuf.getBuffer(ModRenderTypes.SKETCH_GRID);
            final VertexConsumer line = lineBuf.getBuffer(ModRenderTypes.SKETCH_LINES_ON_TOP);
            final PoseStack.Pose pose = poseStack.last();
            int drawn = 0;
            if (AssemblyMateUi.active()) {
                for (final AssemblyMateUi.DraftEndpoint ep : AssemblyMateUi.selectedEndpoints()) {
                    drawn += drawEndpoint(mc, fill, line, pose, cameraPos, ep.bodyId(),
                            ep.endpoint(), SELECTED_FILL, SELECTED_LINE, previews);
                }
            }
            if (highlighted != null) {
                final AssemblyMate mate = AssemblyMateClientState.byId(
                        mc.level.dimension().location(), highlighted);
                if (mate != null) {
                    final AssemblyMateSolver.Status status = AssemblyMateSolver.status(mate,
                            PartClientState.instancesOfBody(
                                    mc.level.dimension().location(), mate.bodyId()));
                    final float[] f = switch (status) {
                        case ACTIVE -> LOCATED_FILL;
                        case DISABLED -> DISABLED_FILL;
                        default -> INVALID_FILL;
                    };
                    final float[] l = switch (status) {
                        case ACTIVE -> LOCATED_LINE;
                        case DISABLED -> DISABLED_LINE;
                        default -> INVALID_LINE;
                    };
                    drawn += drawEndpoint(mc, fill, line, pose, cameraPos, mate.bodyId(),
                            mate.a(), f, l, previews);
                    drawn += drawEndpoint(mc, fill, line, pose, cameraPos, mate.bodyId(),
                            mate.b(), f, l, previews);
                }
            }
            // 右树悬停配合行：高亮该配合引用的零件实例（用户反馈 +4）。
            if (hoveredMate != null) {
                final AssemblyMate mate = AssemblyMateClientState.byId(
                        mc.level.dimension().location(), hoveredMate);
                if (mate != null) {
                    final Set<UUID> instances = new HashSet<>();
                    if (mate.a().isPart()) {
                        instances.add(mate.a().part().instanceId());
                    }
                    if (mate.b().isPart()) {
                        instances.add(mate.b().part().instanceId());
                    }
                    for (final UUID instanceId : instances) {
                        drawn += drawInstanceTint(mc, fill, line, pose, cameraPos,
                                instanceId, MATE_HOVER_FILL, MATE_HOVER_LINE, previews);
                    }
                }
            }
            if (hover != null) {
                drawn += drawEndpoint(mc, fill, line, pose, cameraPos, hover.bodyId(),
                        hover.endpoint(), HOVER_FILL, HOVER_LINE, previews);
            }
            if (sourcePick) {
                final float[] srcFill = {1.00f, 0.55f, 0.10f, 0.20f};
                final float[] srcLine = {1.00f, 0.55f, 0.10f, 0.85f};
                final float[] hovFill = {1.00f, 0.85f, 0.30f, 0.26f};
                final float[] hovLine = {1.00f, 0.80f, 0.20f, 0.95f};
                for (final UUID id : AssemblyUi.selectedSourceIds()) {
                    drawn += drawInstanceTint(mc, fill, line, pose, cameraPos, id,
                            srcFill, srcLine, previews);
                }
                final FeatureHover.Hit fh = FeatureHover.get();
                if (fh != null && fh.instanceId() != null
                        && !AssemblyUi.selectedSourceIds().contains(fh.instanceId())) {
                    drawn += drawInstanceTint(mc, fill, line, pose, cameraPos, fh.instanceId(),
                            hovFill, hovLine, previews);
                }
            }
            if (drawn > 0) {
                fillBuf.endBatch();
                lineBuf.endBatch();
            }
        } catch (final Throwable t) {
            SablestopNow.LOGGER.error("assembly mate renderer failed", t);
        } finally {
            if (fillBuilder != null) {
                try {
                    fillBuilder.close();
                } catch (final RuntimeException ignored) {
                }
            }
            if (lineBuilder != null) {
                try {
                    lineBuilder.close();
                } catch (final RuntimeException ignored) {
                }
            }
        }
    }

    /** 装配体源选择/配合悬停：把某个零件实例整体染上淡色并描出边。 */
    private static int drawInstanceTint(final Minecraft mc, final VertexConsumer fill,
                                        final VertexConsumer line, final PoseStack.Pose pose,
                                        final Vec3 cameraPos, final UUID instanceId,
                                        final float[] fillColor, final float[] lineColor,
                                        final Map<UUID, InstanceTransform> previews) {
        if (instanceId == null || mc.level == null) {
            return 0;
        }
        PartInstance inst = PartClientState.instance(
                mc.level.dimension().location(), instanceId);
        if (inst == null) {
            return 0;
        }
        if (previews != null) {
            final InstanceTransform preview = previews.get(instanceId);
            if (preview != null) {
                inst = inst.withTransform(preview);
            }
        }
        final var sub = ModelPick.byId(inst.bodyId());
        if (sub == null) {
            return 0;
        }
        final Pose3dc bodyPose = ModelPick.poseOf(sub);
        final Pose3dc pose3 = ClientPartInstances.pose(bodyPose, inst);
        if (pose3 == null) {
            return 0;
        }
        int drawn = 0;
        for (final Solid.Placed placed : SolidClientState.placedOfPart(mc.level, inst.partId())) {
            if (placed == null) {
                continue;
            }
            final Features.Graph graph = Features.ofNow(placed);
            for (final Features.Face face : graph.faces()) {
                if (face.triangles() != null) {
                    for (final Vector3d[] tri : face.triangles()) {
                        if (tri == null || tri.length < 3) {
                            continue;
                        }
                        quad(fill, pose, rel(cameraPos, pose3, tri[0]),
                                rel(cameraPos, pose3, tri[1]),
                                rel(cameraPos, pose3, tri[2]),
                                rel(cameraPos, pose3, tri[2]), fillColor);
                        drawn++;
                    }
                }
                if (face.segments() != null) {
                    for (final double[] s : face.segments()) {
                        lineA(line, pose,
                                rel(cameraPos, pose3, new Vector3d(s[0], s[1], s[2])),
                                rel(cameraPos, pose3, new Vector3d(s[3], s[4], s[5])),
                                lineColor);
                        drawn++;
                    }
                }
            }
        }
        return drawn;
    }

    private static int drawEndpoint(final Minecraft mc, final VertexConsumer fill,
                                    final VertexConsumer line, final PoseStack.Pose pose,
                                    final Vec3 cameraPos, final UUID bodyId,
                                    final MateEndpoint endpoint,
                                    final float[] fillColor, final float[] lineColor,
                                    final Map<UUID, InstanceTransform> previews) {
        if (endpoint == null || bodyId == null || mc.level == null) {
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
        if (endpoint.isBody()) {
            return drawBodyFace(fill, line, pose, cameraPos, bodyPose, endpoint.body(),
                    fillColor, lineColor);
        }
        PartInstance inst = PartClientState.instance(
                mc.level.dimension().location(), endpoint.part().instanceId());
        if (inst == null) {
            return 0;
        }
        if (previews != null) {
            final InstanceTransform preview = previews.get(inst.id());
            if (preview != null) {
                inst = inst.withTransform(preview);
            }
        }
        final Pose3dc pose3 = ClientPartInstances.pose(bodyPose, inst);
        if (pose3 == null) {
            return 0;
        }
        final MateGeom geomLocal = endpoint.part().geom();
        final List<Solid.Placed> placed =
                SolidClientState.placedOfPart(mc.level, endpoint.part().partId());
        final Features.Face face = MateGeometryMath.sourceFace(
                endpoint.part().featureId(), geomLocal, placed);
        if (face != null && (geomLocal.kind() == MateGeomKind.PLANE
                || geomLocal.kind() == MateGeomKind.CYLINDER_AXIS)) {
            int drawn = 0;
            if (face.triangles() != null) {
                for (final Vector3d[] tri : face.triangles()) {
                    if (tri == null || tri.length < 3) {
                        continue;
                    }
                    final Vector3d a = rel(cameraPos, pose3, tri[0]);
                    final Vector3d b = rel(cameraPos, pose3, tri[1]);
                    final Vector3d c = rel(cameraPos, pose3, tri[2]);
                    quad(fill, pose, a, b, c, c, fillColor);
                    drawn++;
                }
            }
            if (face.segments() != null) {
                for (final double[] s : face.segments()) {
                    final Vector3d a = rel(cameraPos, pose3,
                            new Vector3d(s[0], s[1], s[2]));
                    final Vector3d b = rel(cameraPos, pose3,
                            new Vector3d(s[3], s[4], s[5]));
                    lineA(line, pose, a, b, lineColor);
                    drawn++;
                }
            }
            return drawn;
        }
        // 棱/圆/点：直接高亮对应的重建元素。
        final MateGeom geom = geomLocal.apply(inst.transform());
        return drawGeom(fill, line, pose, cameraPos, bodyPose, geom, fillColor, lineColor);
    }

    private static int drawBodyFace(final VertexConsumer fill, final VertexConsumer line,
                                    final PoseStack.Pose pose, final Vec3 cameraPos,
                                    final Pose3dc bodyPose, final BodyGeomRef ref,
                                    final float[] fillColor, final float[] lineColor) {
        final Direction dir = Direction.byName(ref.face());
        if (dir == null) {
            return 0;
        }
        final BlockPos block = new BlockPos(ref.blockX(), ref.blockY(), ref.blockZ());
        AABB box = new AABB(ref.minX(), ref.minY(), ref.minZ(),
                ref.maxX(), ref.maxY(), ref.maxZ());
        if (box.getXsize() < 1.0e-6 || box.getYsize() < 1.0e-6 || box.getZsize() < 1.0e-6) {
            box = BodyFaceRef.FULL_BOX;
        }
        final int[] ring = {0, 1, 3, 2};
        final Vector3d[] rel = new Vector3d[4];
        for (int i = 0; i < 4; i++) {
            rel[i] = rel(cameraPos, bodyPose,
                    BodyFaceRef.faceCorner(block, dir, ring[i], box));
        }
        quad(fill, pose, rel[0], rel[1], rel[2], rel[3], fillColor);
        for (int i = 0; i < 4; i++) {
            lineA(line, pose, rel[i], rel[(i + 1) & 3], lineColor);
        }
        return 5;
    }

    private static int drawGeom(final VertexConsumer fill, final VertexConsumer line,
                                final PoseStack.Pose pose, final Vec3 cameraPos,
                                final Pose3dc bodyPose, final MateGeom geom,
                                final float[] fillColor, final float[] lineColor) {
        final Vector3d origin = geom.origin();
        final Vector3d dir = geom.direction();
        final Vector3d u = geom.perpendicular();
        final Vector3d v = new Vector3d(dir).cross(u).normalize();
        int lines = 0;
        switch (geom.kind()) {
            case POINT -> {
                final double s = 0.08;
                lines += line(line, pose, cameraPos, bodyPose,
                        origin.sub(u.mul(s, new Vector3d())),
                        origin.fma(s, u, new Vector3d()), lineColor);
                lines += line(line, pose, cameraPos, bodyPose,
                        origin.sub(v.mul(s, new Vector3d())),
                        origin.fma(s, v, new Vector3d()), lineColor);
                lines += line(line, pose, cameraPos, bodyPose,
                        origin.fma(-s, dir, new Vector3d()),
                        origin.fma(s, dir, new Vector3d()), lineColor);
            }
            case LINE -> {
                final double len = geom.length() > 1.0e-6 ? geom.length() : 1.0;
                lines += line(line, pose, cameraPos, bodyPose,
                        origin.fma(-len * 0.5, dir, new Vector3d()),
                        origin.fma(len * 0.5, dir, new Vector3d()), lineColor);
            }
            case PLANE -> {
                final double half = Math.max(0.25, geom.length() > 1.0e-6 ? geom.length() : 0.5);
                final Vector3d a = origin.fma(-half, u, new Vector3d()).fma(-half, v, new Vector3d());
                final Vector3d b = origin.fma(half, u, new Vector3d()).fma(-half, v, new Vector3d());
                final Vector3d c = origin.fma(half, u, new Vector3d()).fma(half, v, new Vector3d());
                final Vector3d d = origin.fma(-half, u, new Vector3d()).fma(half, v, new Vector3d());
                quad(fill, pose,
                        rel(cameraPos, bodyPose, a), rel(cameraPos, bodyPose, b),
                        rel(cameraPos, bodyPose, c), rel(cameraPos, bodyPose, d), fillColor);
                lines++;
                lines += line(line, pose, cameraPos, bodyPose, a, b, lineColor);
                lines += line(line, pose, cameraPos, bodyPose, b, c, lineColor);
                lines += line(line, pose, cameraPos, bodyPose, c, d, lineColor);
                lines += line(line, pose, cameraPos, bodyPose, d, a, lineColor);
            }
            case CIRCLE -> {
                lines += circle(line, pose, cameraPos, bodyPose, origin, u, v,
                        geom.radius(), lineColor);
            }
            case CYLINDER_AXIS -> {
                final double len = geom.length() > 1.0e-6 ? geom.length() : 1.0;
                lines += line(line, pose, cameraPos, bodyPose,
                        origin.fma(-len * 0.5, dir, new Vector3d()),
                        origin.fma(len * 0.5, dir, new Vector3d()), lineColor);
                lines += circle(line, pose, cameraPos, bodyPose, origin, u, v,
                        geom.radius(), lineColor);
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
                            final Vector3d aLocal, final Vector3d bLocal,
                            final float[] color) {
        lineA(vc, pose, rel(cameraPos, bodyPose, aLocal), rel(cameraPos, bodyPose, bLocal),
                color);
        return 1;
    }

    /** 与模型界面 {@code SketchRenderer.lineA} 相同的绘制方式。 */
    private static void lineA(final VertexConsumer vc, final PoseStack.Pose pose,
                              final Vector3d a, final Vector3d b, final float[] color) {
        vc.addVertex(pose, (float) a.x, (float) a.y, (float) a.z)
                .setColor(color[0], color[1], color[2], color[3])
                .setNormal(pose, 0.0f, 1.0f, 0.0f);
        vc.addVertex(pose, (float) b.x, (float) b.y, (float) b.z)
                .setColor(color[0], color[1], color[2], color[3])
                .setNormal(pose, 0.0f, 1.0f, 0.0f);
    }

    private static void quad(final VertexConsumer vc, final PoseStack.Pose pose,
                             final Vector3d a, final Vector3d b, final Vector3d c,
                             final Vector3d d, final float[] color) {
        vertex(vc, pose, a, color);
        vertex(vc, pose, b, color);
        vertex(vc, pose, c, color);
        vertex(vc, pose, d, color);
    }

    private static void vertex(final VertexConsumer vc, final PoseStack.Pose pose,
                               final Vector3d p, final float[] color) {
        vc.addVertex(pose, (float) p.x, (float) p.y, (float) p.z)
                .setColor(color[0], color[1], color[2], color[3]);
    }

    private static Vector3d rel(final Vec3 cameraPos, final Pose3dc pose,
                                final Vector3d local) {
        final Vector3d world = pose.transformPosition(local, new Vector3d());
        return world.sub(cameraPos.x, cameraPos.y, cameraPos.z);
    }
}
