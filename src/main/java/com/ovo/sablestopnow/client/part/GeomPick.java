package com.ovo.sablestopnow.client.part;

import com.ovo.sablestopnow.client.model.BoxPick;
import com.ovo.sablestopnow.client.model.ModelCamera;
import com.ovo.sablestopnow.client.model.ModelUi;
import com.ovo.sablestopnow.geom.BodyMateGeometry;
import com.ovo.sablestopnow.geom.ModelPick;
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
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.UUID;

/**
 * 配合几何拾取（P5，§6.2 / §6.4）。
 *
 * <p>**不再先选配合类型**：射线直接命中模型重建出来的真实面/棱/点，按“重建元素”
 * 生成端点（面=平面/圆柱轴，棱=直线/圆弧，角点=点）。两端选好以后由左栏列出
 * 这对元素可用的配合类型（用户反馈 #8）。
 *
 * <p>拾取与悬停高亮使用同一套重建面逻辑（与 {@code FeatureHover} 一致）：
 * 悬停到什么面/棱/点，选中的就是那个元素。
 *
 * <p>拾取规则：
 * <ul>
 *   <li>默认优先级：面 / 圆柱面 &gt; 线（含圆边）&gt; 点（R5-11）。</li>
 *   <li>按住 Alt：反转优先级，并且用**射线到棱线/圆边/角点的最近距离**判定，
 *       不受面被斜视（掠射）时命中点滑远的影响；整件模型的边线都会参与候选，
 *       被前面实体挡住的边不会误选。</li>
 *   <li>圆角生成的圆柱面与平面一样始终按“面”处理；以前用命中点到轴线的轴向
 *       偏移当分数，短圆角柱面几乎整块都被边界线/圆抢走。</li>
 * </ul>
 */
public final class GeomPick {

    /** 当前悬停到的可引用端点。 */
    public record Hit(UUID bodyId, MateEndpoint endpoint, String label, double worldDistance) {
    }

    /** 一个重建面的候选几何缓存（含包围球，用于按住 Alt 时快速跳过远处面）。 */
    private record FaceInfo(List<MateGeom> geoms, Vector3d center, double radius) {
    }

    /** 按住 Alt 时扫描到的近射线棱线/圆边/角点候选。 */
    private record FineCandidate(int priority, double ratio, double depth, Hit hit) {
    }

    private static final IdentityHashMap<Features.Face, FaceInfo> FACE_CACHE =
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
     * 每帧刷新悬停候选（直接按重建元素选取，不按配合类型过滤）。
     *
     * @param firstEndpoint 第一端（未选为 null），用于排除同一实例/结构面-结构面
     */
    public static void update(final Minecraft mc, final UUID targetBodyId,
                              @Nullable final MateEndpoint firstEndpoint) {
        hover = null;
        if (mc == null || mc.level == null || mc.player == null || targetBodyId == null
                || mc.screen != null || ModelUi.pointerOverPanel()) {
            return;
        }
        final UUID firstInstanceId = firstEndpoint != null && firstEndpoint.isPart()
                ? firstEndpoint.part().instanceId() : null;
        final boolean firstIsBody = firstEndpoint != null && firstEndpoint.isBody();
        final Level level = mc.level;
        final Vec3 from = ModelCamera.rayOrigin(mc);
        final Vec3 dir = ModelCamera.rayDirection(mc);
        if (from == null || dir == null) {
            return;
        }
        if (!(SubLevelContainer.getContainer(level) instanceof ClientSubLevelContainer container)) {
            return;
        }
        final Vector3d worldDir = new Vector3d(dir.x, dir.y, dir.z);
        if (worldDir.lengthSquared() < 1.0e-18) {
            return;
        }
        worldDir.normalize();
        Hit best = null;
        double bestWorld = Double.MAX_VALUE;
        /** 整件模型离相机最近的面命中距离（用于按住 Alt 时剔除被挡住的边线候选）。 */
        double nearestSurfaceWorld = Double.MAX_VALUE;
        final long window = mc.getWindow() == null ? 0L : mc.getWindow().getWindow();
        final boolean fine = window != 0L
                && (GLFW.glfwGetKey(window, GLFW.GLFW_KEY_LEFT_ALT) == GLFW.GLFW_PRESS
                || GLFW.glfwGetKey(window, GLFW.GLFW_KEY_RIGHT_ALT) == GLFW.GLFW_PRESS);
        final List<FineCandidate> fineCandidates = fine ? new ArrayList<>() : null;

        // 1) 零件实例上的重建面/棱/点。
        final Vec3 far = from.add(worldDir.x * 512.0, worldDir.y * 512.0, worldDir.z * 512.0);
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
                final double poseScale = scaleOf(pose);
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
                    final Features.Graph graph = Features.ofNow(placed);
                    for (final Features.Face face : graph.faces()) {
                        if (face == null || face.triangles() == null) {
                            continue;
                        }
                        final FaceInfo info = faceInfo(graph.solidId(), face);
                        final double t = nearestTriangle(localFrom, localDir, face);
                        if (t > 0.0 && Double.isFinite(t)) {
                            final Vector3d localHit = localFrom.fma(t, localDir, new Vector3d());
                            final Vector3d worldHit = pose.transformPosition(localHit, new Vector3d());
                            final double worldDist = worldHit.distance(from.x, from.y, from.z);
                            if (worldDist < nearestSurfaceWorld) {
                                nearestSurfaceWorld = worldDist;
                            }
                            if (worldDist < bestWorld) {
                                final double tol = MateGeometryMath.pickTolerance(worldDist);
                                MateGeom chosen = null;
                                int chosenPriority = Integer.MAX_VALUE;
                                double chosenScore = Double.MAX_VALUE;
                                for (final MateGeom geom : info.geoms()) {
                                    final double score =
                                            MateGeometryMath.surfaceDistance(localHit, geom);
                                    final int priority = MateGeometryMath.pickPriority(
                                            geom.kind(), score, tol, fine);
                                    if (priority < chosenPriority
                                            || (priority == chosenPriority && score < chosenScore)) {
                                        chosenPriority = priority;
                                        chosenScore = score;
                                        chosen = geom;
                                    }
                                }
                                if (chosen != null) {
                                    best = partHit(targetBodyId, instance, graph, chosen, worldDist);
                                    bestWorld = worldDist;
                                }
                            }
                        }
                        if (fine) {
                            scanFineCandidates(targetBodyId, instance, graph, info,
                                    poseScale, localFrom, localDir, fineCandidates);
                        }
                    }
                }
            }
        }

        // 2) 按住 Alt：优先选择近射线的棱线/圆边/角点；被前面实体挡住的候选剔除。
        if (fine && fineCandidates != null && !fineCandidates.isEmpty()) {
            final double slack = nearestSurfaceWorld >= Double.MAX_VALUE / 2.0 ? 0.0
                    : Math.max(0.08, nearestSurfaceWorld * 0.015);
            FineCandidate chosenFine = null;
            for (final FineCandidate candidate : fineCandidates) {
                if (nearestSurfaceWorld < Double.MAX_VALUE / 2.0
                        && candidate.depth() > nearestSurfaceWorld + slack) {
                    continue;
                }
                if (chosenFine == null
                        || candidate.priority() < chosenFine.priority()
                        || (candidate.priority() == chosenFine.priority()
                        && candidate.ratio() < chosenFine.ratio())) {
                    chosenFine = candidate;
                }
            }
            if (chosenFine != null) {
                best = chosenFine.hit();
            }
        }

        // 3) 所在物理结构的方块面：只有射线完全没有命中模型零件时才允许选到，
        //    避免穿透模型选到下方结构方块（用户反馈 R5-4）。
        if (best == null && !firstIsBody) {
            final ModelPick.BoxHit blockHit = ModelPick.raycastFrom(from, dir, 128.0);
            if (blockHit != null && blockHit.body() != null
                    && targetBodyId.equals(blockHit.body().getUniqueId())) {
                final double blockDist = from.distanceTo(blockHit.baseHit());
                final BoxPick.Hit boxHit = BoxPick.nearest(mc);
                final boolean occludedByPart = boxHit != null && boxHit.instanceId() != null
                        && targetBodyId.equals(boxHit.body())
                        && from.distanceTo(new Vec3(boxHit.worldPoint().x(),
                        boxHit.worldPoint().y(), boxHit.worldPoint().z())) <= blockDist + 1.0e-4;
                if (!occludedByPart) {
                    final BodyGeomRef ref = BodyMateGeometry.faceRef(blockHit);
                    if (ref != null) {
                        best = new Hit(targetBodyId, MateEndpoint.ofBody(ref),
                                Component.translatable("part.mate.body_face").getString()
                                        + " · " + geomName(MateGeomKind.PLANE),
                                blockDist);
                    }
                }
            }
        }
        hover = best;
    }

    // ============ 按住 Alt 的精细拾取 ============

    /**
     * 扫描一个重建面上的棱线/圆边/角点候选：按射线到候选几何的最近距离判定，
     * 而不是按“射线打到面的交点”到候选的距离（斜视面时交点会滑出很远）。
     */
    private static void scanFineCandidates(final UUID targetBodyId, final PartInstance instance,
                                           final Features.Graph graph, final FaceInfo info,
                                           final double scale, final Vector3d localFrom,
                                           final Vector3d localDir, final List<FineCandidate> out) {
        // 面的包围球快速剔除：中心到射线的距离超过半径 + 容差就不可能命中。
        final double localCamDist = info.center().distance(localFrom);
        final double preTolLocal =
                MateGeometryMath.pickTolerance(localCamDist * scale) / scale;
        final MateGeometryMath.RayNearest centerRay =
                MateGeometryMath.rayToPoint(localFrom, localDir, info.center());
        if (centerRay.distance() > info.radius() + preTolLocal) {
            return;
        }
        for (final MateGeom geom : info.geoms()) {
            final MateGeomKind kind = geom.kind();
            if (kind != MateGeomKind.POINT && kind != MateGeomKind.LINE
                    && kind != MateGeomKind.CIRCLE) {
                continue;
            }
            final MateGeometryMath.RayNearest near;
            if (kind == MateGeomKind.POINT) {
                near = MateGeometryMath.rayToPoint(localFrom, localDir, geom.origin());
            } else if (kind == MateGeomKind.LINE) {
                final Vector3d o = geom.origin();
                final Vector3d d = geom.direction();
                final double half = geom.length() > 1.0e-9 ? geom.length() * 0.5 : 0.0;
                if (half <= 0.0) {
                    near = MateGeometryMath.rayToPoint(localFrom, localDir, o);
                } else {
                    near = MateGeometryMath.rayToSegment(localFrom, localDir,
                            new Vector3d(o).fma(-half, d), new Vector3d(o).fma(half, d));
                }
            } else {
                near = MateGeometryMath.rayToCircle(localFrom, localDir,
                        geom.origin(), geom.direction(), geom.radius());
            }
            if (!(near.along() > 0.0) || !Double.isFinite(near.distance())) {
                continue;
            }
            final double depthWorld = near.along() * scale;
            final double distWorld = near.distance() * scale;
            final double tolWorld = MateGeometryMath.pickTolerance(depthWorld);
            if (distWorld > tolWorld) {
                continue;
            }
            final int priority = kind == MateGeomKind.POINT ? 1 : 0;
            out.add(new FineCandidate(priority, distWorld / tolWorld, depthWorld,
                    partHit(targetBodyId, instance, graph, geom, depthWorld)));
        }
    }

    private static double scaleOf(final Pose3dc pose) {
        if (pose == null) {
            return 1.0;
        }
        final Vector3d s = new Vector3d(pose.scale());
        final double max = Math.max(Math.abs(s.x), Math.max(Math.abs(s.y), Math.abs(s.z)));
        return max > 1.0e-6 ? max : 1.0;
    }

    private static Hit partHit(final UUID targetBodyId, final PartInstance instance,
                               final Features.Graph graph, final MateGeom geom,
                               final double worldDist) {
        final PartGeomRef ref = new PartGeomRef(instance.id(), instance.partId(),
                graph.solidId(), geom, geom.fingerprint(), true);
        final String label = instance.name() + " #" + instance.instanceNo()
                + " · " + geomName(geom.kind());
        return new Hit(targetBodyId, MateEndpoint.ofPart(ref), label, worldDist);
    }

    // ============ 候选几何缓存 ============

    private static FaceInfo faceInfo(final UUID featureId, final Features.Face face) {
        FaceInfo cached = FACE_CACHE.get(face);
        if (cached != null) {
            return cached;
        }
        final List<MateGeom> out = new ArrayList<>();
        for (final MateGeometryMath.Candidate candidate
                : MateGeometryMath.faceCandidates(featureId, face)) {
            out.add(candidate.geom());
        }
        final Vector3d center = face.origin() == null
                ? new Vector3d() : new Vector3d(face.origin());
        double radius = 0.0;
        if (face.triangles() != null) {
            for (final Vector3d[] tri : face.triangles()) {
                if (tri == null) {
                    continue;
                }
                for (final Vector3d p : tri) {
                    if (p != null) {
                        radius = Math.max(radius, p.distance(center));
                    }
                }
            }
        }
        final FaceInfo info = new FaceInfo(List.copyOf(out), center, radius);
        if (FACE_CACHE.size() > 4096) {
            FACE_CACHE.clear();
        }
        FACE_CACHE.put(face, info);
        return info;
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
