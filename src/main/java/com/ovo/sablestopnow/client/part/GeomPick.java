package com.ovo.sablestopnow.client.part;

import com.ovo.sablestopnow.client.model.ModelCamera;
import com.ovo.sablestopnow.client.model.ModelUi;
import com.ovo.sablestopnow.geom.BodyMateGeometry;
import com.ovo.sablestopnow.geom.ModelPick;
import com.ovo.sablestopnow.part.AssemblyMateKind;
import com.ovo.sablestopnow.part.AssemblyMateSolver;
import com.ovo.sablestopnow.part.BodyGeomRef;
import com.ovo.sablestopnow.part.MateEndpoint;
import com.ovo.sablestopnow.part.MateGeom;
import com.ovo.sablestopnow.part.MateGeomKind;
import com.ovo.sablestopnow.part.MateGeometryMath;
import com.ovo.sablestopnow.part.PartGeomRef;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.sketch.Features;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidClientState;
import dev.ryanhcode.sable.api.sublevel.ClientSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.UUID;

/**
 * 新配合的统一几何拾取（P5，§6.2 / §6.4）。
 *
 * <p>世界射线 → 实例局部 → 定义几何；当前只做同一装配体（同一 body）内部。
 * 与选择标记/正视此面共用同一套实例位姿换算。候选几何（圆/圆柱等）按面缓存，
 * 不在每帧重新拟合。
 *
 * <p>元素过滤：先按配合类型只允许该类型可用的几何元素（重合/距离：点线面；
 * 角度：线面；同心：圆/圆柱轴），选定第一端后再按两端组合兼容性过滤。
 */
public final class GeomPick {

    /** 当前悬停到的可引用端点。 */
    public record Hit(UUID bodyId, MateEndpoint endpoint, String label, double worldDistance) {
    }

    private static final IdentityHashMap<Features.Face, List<MateGeom>> FACE_CACHE =
            new IdentityHashMap<>();
    @Nullable
    private static Hit hover;

    private GeomPick() {
    }

    @Nullable
    public static Hit hover() {
        return hover;
    }

    public static void clear() {
        hover = null;
    }

    /**
     * 每帧刷新悬停候选。
     *
     * @param firstKind       第一端几何类型（未选为 null）
     * @param firstInstanceId 第一端零件实例（第一端是结构面时为 null）
     * @param firstIsBody     第一端是否结构面
     */
    public static void update(final Minecraft mc, final UUID targetBodyId,
                              final AssemblyMateKind kind,
                              @Nullable final MateGeomKind firstKind,
                              @Nullable final UUID firstInstanceId,
                              final boolean firstIsBody) {
        hover = null;
        if (mc == null || mc.level == null || mc.player == null || targetBodyId == null
                || kind == null || mc.screen != null || ModelUi.pointerOverPanel()) {
            return;
        }
        final Level level = mc.level;
        final Vec3 from = ModelCamera.rayOrigin(mc);
        final Vec3 dir = ModelCamera.rayDirection(mc);
        if (from == null || dir == null) {
            return;
        }
        if (!(SubLevelContainer.getContainer(level) instanceof ClientSubLevelContainer container)) {
            return;
        }
        Hit best = null;
        double bestWorld = Double.MAX_VALUE;

        // 1) 零件实例几何。
        final Vec3 far = from.add(dir.scale(512.0));
        final Vector3d worldFar = new Vector3d(far.x, far.y, far.z);
        for (final ClientSubLevel sub : container.getAllSubLevels()) {
            if (sub.isRemoved() || sub.renderPose() == null
                    || !targetBodyId.equals(sub.getUniqueId())) {
                continue;
            }
            final Pose3dc bodyPose = sub.renderPose();
            for (final PartInstance instance
                    : ClientPartInstances.renderableOfBody(level, targetBodyId)) {
                if (instance.driver() != null || !instance.mateEnabled()) {
                    continue;
                }
                if (firstKind != null && firstIsBody) {
                    // 第一端是结构面时第二端仍可选任意零件；此条仅保留清晰语义。
                }
                if (firstInstanceId != null && firstInstanceId.equals(instance.id())) {
                    continue;
                }
                final List<Solid.Placed> placedList =
                        SolidClientState.placedOfPart(level, instance.partId());
                if (placedList == null || placedList.isEmpty()) {
                    continue;
                }
                final Pose3dc pose = ClientPartInstances.pose(bodyPose, instance);
                if (pose == null) {
                    continue;
                }
                final Vector3d localFrom = pose.transformPositionInverse(
                        new Vector3d(from.x, from.y, from.z), new Vector3d());
                final Vector3d localFar = pose.transformPositionInverse(worldFar, new Vector3d());
                final Vector3d localDir = localFar.sub(localFrom);
                if (localDir.lengthSquared() < 1.0e-18) {
                    continue;
                }
                localDir.normalize();
                for (final Solid.Placed placed : placedList) {
                    if (placed == null || placed.solid() == null) {
                        continue;
                    }
                    final Features.Graph graph = Features.of(placed);
                    for (final Features.Face face : graph.faces()) {
                        final double t = nearestTriangle(localFrom, localDir, face);
                        if (!(t > 0.0) || !Double.isFinite(t)) {
                            continue;
                        }
                        final Vector3d localHit = localFrom.fma(t, localDir, new Vector3d());
                        final Vector3d worldHit = pose.transformPosition(localHit, new Vector3d());
                        final double worldDist = worldHit.distance(from.x, from.y, from.z);
                        if (worldDist >= bestWorld) {
                            continue;
                        }
                        final double tol = Math.max(0.05, worldDist * 0.015);
                        MateGeom chosen = null;
                        int chosenPriority = Integer.MAX_VALUE;
                        double chosenScore = Double.MAX_VALUE;
                        for (final MateGeom geom : faceCandidates(graph.solidId(), face)) {
                            if (!AssemblyMateSolver.kindAllowed(kind, geom.kind())) {
                                continue;
                            }
                            if (firstKind != null
                                    && !AssemblyMateSolver.compatible(kind, firstKind, geom.kind())) {
                                continue;
                            }
                            final int priority = priority(geom.kind(), localHit, geom, tol);
                            final double score = score(geom.kind(), localHit, geom);
                            if (priority < chosenPriority
                                    || (priority == chosenPriority && score < chosenScore)) {
                                chosenPriority = priority;
                                chosenScore = score;
                                chosen = geom;
                            }
                        }
                        if (chosen == null) {
                            continue;
                        }
                        final PartGeomRef ref = new PartGeomRef(instance.id(), instance.partId(),
                                graph.solidId(), chosen, chosen.fingerprint(), true);
                        final String label = instance.name() + " #" + instance.instanceNo()
                                + " · " + geomName(chosen.kind());
                        best = new Hit(targetBodyId, MateEndpoint.ofPart(ref), label, worldDist);
                        bestWorld = worldDist;
                    }
                }
            }
        }

        // 2) 所在物理结构方块面。
        final ModelPick.BoxHit blockHit = ModelPick.raycastFrom(from, dir, 128.0);
        if (blockHit != null && blockHit.body() != null
                && targetBodyId.equals(blockHit.body().getUniqueId())
                && AssemblyMateSolver.kindAllowed(kind, MateGeomKind.PLANE)
                && (firstKind == null
                        || AssemblyMateSolver.compatible(kind, firstKind, MateGeomKind.PLANE))
                && !firstIsBody) {
            final double worldDist = from.distanceTo(blockHit.baseHit());
            if (worldDist < bestWorld) {
                final BodyGeomRef ref = BodyMateGeometry.faceRef(blockHit);
                if (ref != null) {
                    best = new Hit(targetBodyId, MateEndpoint.ofBody(ref),
                            Component.translatable("part.mate.body_face").getString()
                                    + " · " + geomName(MateGeomKind.PLANE),
                            worldDist);
                    bestWorld = worldDist;
                }
            }
        }
        hover = best;
    }

    // ============ 候选几何缓存 ============

    private static List<MateGeom> faceCandidates(final UUID featureId, final Features.Face face) {
        List<MateGeom> cached = FACE_CACHE.get(face);
        if (cached != null) {
            return cached;
        }
        final List<MateGeom> out = new ArrayList<>();
        for (final MateGeometryMath.Candidate candidate
                : MateGeometryMath.candidates(featureId, List.of(face), List.of())) {
            out.add(candidate.geom());
        }
        cached = List.copyOf(out);
        if (FACE_CACHE.size() > 4096) {
            FACE_CACHE.clear();
        }
        FACE_CACHE.put(face, cached);
        return cached;
    }

    // ============ 命中评分 ============

    private static int priority(final MateGeomKind kind, final Vector3d hit,
                                final MateGeom geom, final double tol) {
        final double d = score(kind, hit, geom);
        return switch (kind) {
            case POINT -> d <= tol ? 0 : 4;
            case LINE -> d <= tol ? 1 : 5;
            case CIRCLE -> d <= tol ? 2 : 6;
            case PLANE, CYLINDER_AXIS -> 3;
        };
    }

    private static double score(final MateGeomKind kind, final Vector3d hit, final MateGeom geom) {
        final Vector3d origin = geom.origin();
        final Vector3d dir = geom.direction();
        return switch (kind) {
            case POINT -> hit.distance(origin);
            case LINE -> distancePointSegment(hit, origin, dir, geom.length());
            case PLANE -> Math.abs(new Vector3d(hit).sub(origin).dot(dir));
            case CIRCLE -> {
                final Vector3d d = new Vector3d(hit).sub(origin);
                final double off = Math.abs(d.dot(dir));
                d.fma(-d.dot(dir), dir);
                final double radial = d.length();
                yield Math.hypot(radial - geom.radius(), off);
            }
            case CYLINDER_AXIS -> {
                final Vector3d d = new Vector3d(hit).sub(origin);
                final Vector3d perp = d.fma(-d.dot(dir), dir, new Vector3d());
                yield Math.abs(perp.length() - geom.radius()) + Math.abs(d.dot(dir));
            }
        };
    }

    private static double distancePointSegment(final Vector3d p, final Vector3d origin,
                                               final Vector3d dir, final double length) {
        final Vector3d d = new Vector3d(p).sub(origin);
        double t = d.dot(dir);
        if (length > 1.0e-6) {
            t = Math.max(-length * 0.5, Math.min(length * 0.5, t));
        }
        return d.sub(dir.mul(t)).length();
    }

    private static String geomName(final MateGeomKind kind) {
        return Component.translatable("part.mate.geom." + kind.id()).getString();
    }

    private static double nearestTriangle(final Vector3d origin, final Vector3d dir,
                                          final Features.Face face) {
        double best = -1.0;
        if (face == null || face.triangles() == null) {
            return best;
        }
        for (final Vector3d[] tri : face.triangles()) {
            if (tri == null || tri.length < 3) {
                continue;
            }
            final double t = rayTriangle(origin, dir, tri[0], tri[1], tri[2]);
            if (t > 0.0 && (best < 0.0 || t < best)) {
                best = t;
            }
        }
        return best;
    }

    private static double rayTriangle(final Vector3d o, final Vector3d d,
                                      final Vector3d a, final Vector3d b, final Vector3d c) {
        final Vector3d e1 = new Vector3d(b).sub(a);
        final Vector3d e2 = new Vector3d(c).sub(a);
        final Vector3d pv = new Vector3d(d).cross(e2);
        final double det = e1.dot(pv);
        if (Math.abs(det) < 1.0e-9) {
            return -1.0;
        }
        final double inv = 1.0 / det;
        final Vector3d tv = new Vector3d(o).sub(a);
        final double u = tv.dot(pv) * inv;
        if (u < -1.0e-6 || u > 1.0 + 1.0e-6) {
            return -1.0;
        }
        final Vector3d qv = new Vector3d(tv).cross(e1);
        final double v = new Vector3d(d).dot(qv) * inv;
        if (v < -1.0e-6 || u + v > 1.0 + 1.0e-6) {
            return -1.0;
        }
        return new Vector3d(e2).dot(qv) * inv;
    }
}
