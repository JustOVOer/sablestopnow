package com.ovo.sablestopnow.client.model;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.sketch.Features;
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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * **功能触发点**的运行期逻辑（客户端）：
 * <ul>
 *   <li>每 tick 用玩家眼睛射线判定两种触发方式（可同时开）：
 *     <ul>
 *       <li>半径触发：射线穿过触发点所在平面上的圆；</li>
 *       <li>面内触发：射线打中触发点**所在的那个面**（白色高亮面边缘）。</li>
 *     </ul>
 *     两者都必须在**可触及范围**内。</li>
 *   <li>渲染：编辑模式下把当前维度的触发点都画出来（白色，便于编辑）；
 *       正常游玩里**只有命中的那一个**表现出来（半径模式展开圆、面模式高亮边缘）；</li>
 *   <li>准星旁浮现对应功能提示；右键触发。</li>
 * </ul>
 */
@EventBusSubscriber(modid = SablestopNow.MOD_ID, value = Dist.CLIENT)
public final class TriggerClient {

    private TriggerClient() {
    }

    /** 命中的触发点（null = 视线没命中任何触发点）。 */
    @Nullable
    private static UUID activeId;
    @Nullable
    private static UUID activeInstanceId;
    /** 命中方式：半径（圆）/ 面。两者可同时为真。 */
    private static boolean activeByRadius;
    private static boolean activeByFace;
    /** 面内触发时高亮用的边界段（局部坐标）。 */
    private static List<double[]> activeFaceSegs = List.of();
    /** 激活开始的时间（毫秒），用于展开动画。 */
    private static long activeSince;
    /** 上一帧右键是否按下（边沿检测）。 */
    private static boolean useWasDown;

    /** 展开动画时长（毫秒）。 */
    private static final long EXPAND_MS = 260L;

    @Nullable
    public static UUID activeId() {
        return activeId;
    }

    @Nullable
    public static UUID activeInstanceId() {
        return activeInstanceId;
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
            clearActive();
            return;
        }
        final double reach = player.blockInteractionRange();
        final Vec3 eye = player.getEyePosition(1.0f);
        final Vec3 look = player.getLookAngle();
        UUID best = null;
        UUID bestInstance = null;
        double bestT = Double.MAX_VALUE;
        boolean bestRadius = false;
        boolean bestFace = false;
        List<double[]> bestSegs = List.of();
        final var container = dev.ryanhcode.sable.api.sublevel.SubLevelContainer.getContainer(level);
        if (!(container instanceof final dev.ryanhcode.sable.api.sublevel.ClientSubLevelContainer c)) {
            clearActive();
            return;
        }
        for (final ClientSubLevel sub : c.getAllSubLevels()) {
            if (sub.isRemoved() || sub.renderPose() == null) {
                continue;
            }
            for (final com.ovo.sablestopnow.part.PartInstance instance
                    : com.ovo.sablestopnow.client.part.ClientPartInstances
                            .renderableOfBody(level, sub.getUniqueId())) {
              final Pose3dc pose = com.ovo.sablestopnow.client.part.ClientPartInstances
                      .pose(sub.renderPose(), instance);
              for (final Solid solid : SolidClientState.ofPart(instance.partId())) {
                final Solid.Shape.TriggerPoint tp = solid.trigger();
                if (tp == null) {
                    continue;
                }
                final org.joml.Matrix4d anim =
                        com.ovo.sablestopnow.anim.AnimationClientState.attachedMatrix(
                                instance.id(), solid.id(), true);
                final Vec3 center = toWorld(pose, anim, tp.ox(), tp.oy(), tp.oz());
            // 粗筛：玩家得够得着（面可能很大，给 6 格余量）
            if (player.position().distanceTo(center) > reach + Math.max(tp.radius(), 6.0)) {
                continue;
            }
            boolean hitRadius = false;
            double tMin = Double.MAX_VALUE;
            if (tp.radiusOn()) {
                final Vector3d localN = new Vector3d(tp.nx(), tp.ny(), tp.nz());
                final Vector3d n = pose.transformNormal(
                        com.ovo.sablestopnow.anim.AnimationMath.transformNormal(anim, localN),
                        new Vector3d()).normalize();
                final double denom = look.x * n.x + look.y * n.y + look.z * n.z;
                if (Math.abs(denom) > 1.0e-6) {
                    final double t = ((center.x - eye.x) * n.x + (center.y - eye.y) * n.y
                            + (center.z - eye.z) * n.z) / denom;
                    if (t > 0.0) {
                        final Vec3 hit = eye.add(look.scale(t));
                        if (hit.distanceTo(center) <= tp.radius()
                                && player.position().distanceTo(center) <= reach) {
                            hitRadius = true;
                            tMin = Math.min(tMin, t);
                        }
                    }
                }
            }
            boolean hitFace = false;
            List<double[]> faceSegs = List.of();
            if (tp.faceOn() && tp.sourceSolid() != null) {
                final Features.Face face = faceOf(level, instance.partId(),
                        tp.sourceSolid(), tp.sourceFace(), tp);
                if (FIRST_FACE_LOG.add(solid.id())) {
                    SablestopNow.LOGGER.info("[trigger] face-mode trigger={} src={} faceId={} found={}",
                            solid.index(), tp.sourceSolid(), tp.sourceFace(),
                            face == null ? "null" : (face.triangles().size() + " tris/"
                                    + (face.segments() == null ? 0 : face.segments().size()) + " segs"));
                }
                if (face != null) {
                    final double tf = rayFace(eye, look, pose, face, Math.max(reach, 32.0), anim);
                    if (tf > 0.0) {
                        // 面命中和半径命中是**两个独立开关**：同时开时两个表现都要出
                        hitFace = true;
                        faceSegs = face.segments() == null ? List.of() : face.segments();
                        if (tf < tMin) {
                            tMin = tf;
                        }
                    }
                }
            }
            if (!hitRadius && !hitFace) {
                continue;
            }
            if (tMin >= bestT) {
                continue;
            }
            bestT = tMin;
            best = solid.id();
            bestInstance = instance.id();
            bestRadius = hitRadius;
            bestFace = hitFace;
            bestSegs = faceSegs;
              }
            }
        }
        if (best == null) {
            clearActive();
        } else {
            if (!best.equals(activeId) || !java.util.Objects.equals(bestInstance, activeInstanceId)) {
                activeId = best;
                activeInstanceId = bestInstance;
                activeSince = System.currentTimeMillis();
            }
            activeByRadius = bestRadius;
            activeByFace = bestFace;
            activeFaceSegs = bestSegs;
        }
        // 右键：命中触发点 ⇒ 请求服务端执行它的功能（坐下）。
        final boolean useDown = mc.options.keyUse.isDown();
        final boolean useEdge = useDown && !useWasDown;
        useWasDown = useDown;
        if (useEdge && activeId != null && activeInstanceId != null
                && mc.screen == null && !ModelMode.isOn()) {
            com.ovo.sablestopnow.network.TriggerNetworking.send(activeInstanceId, activeId);
        }
    }

    private static void clearActive() {
        activeId = null;
        activeInstanceId = null;
        activeByRadius = false;
        activeByFace = false;
        activeFaceSegs = List.of();
    }

    /** 面缓存：按"源实体 id"缓存（网格对象换了就重建）。 */
    private static final Map<UUID, Object[]> FACE_CACHE = new HashMap<>();
    /** 诊断：每个触发点只提醒一次"面找不到"。 */
    private static final java.util.Set<Integer> FACE_WARNED = new java.util.HashSet<>();
    private static final java.util.Set<UUID> FIRST_FACE_LOG = new java.util.HashSet<>();

    /**
     * 取触发点所在的**面**（面内触发用）。
     *
     * <p>优先按存档里的 `sourceSolid + sourceFace` 找；找不到时**回退**到
     * "在这个结构的所有面里找包含该点的那个面" —— 因为面 id 是每次重建算出来的，
     * 上游网格一变就可能对不上（用户实测"面内触发没生效"）。
     */
    @Nullable
    private static Features.Face faceOf(final Level level, final UUID bodyId,
                                        final UUID solidId, final int faceId,
                                        final Solid.Shape.TriggerPoint tp) {
        final Vector3d p = new Vector3d(tp.ox(), tp.oy(), tp.oz());
        // ① 精确 id（源实体 + 面 id）
        if (solidId != null) {
            final List<Features.Face> faces = facesOf(level, solidId);
            for (final Features.Face f : faces) {
                if (f.id() == faceId) {
                    return f;
                }
            }
        }
        // ② 回退：同一结构里"包含这个点"的面（点就在面上 ⇒ 到三角形的距离≈0）
        Features.Face best = null;
        double bestArea = Double.MAX_VALUE;
        for (final Solid.Placed placed : SolidClientState.placed(level)) {
            if (!placed.solid().body().equals(bodyId)) {
                continue;
            }
            if (solidId != null && !placed.solid().id().equals(solidId)) {
                // 先只找源实体；源实体找不到再放开到整个结构
                continue;
            }
            for (final Features.Face f : facesOf(level, placed.solid().id())) {
                if (f.triangles().isEmpty() || pointFaceDistance(p, f) > 5.0e-3) {
                    continue;
                }
                if (f.area() < bestArea) {
                    bestArea = f.area();
                    best = f;
                }
            }
        }
        if (best == null) {
            // 最后兜底：不限结构、容差放宽到 5cm（网格焊接/修复可能让点偏离几毫米~几厘米）
            for (final Solid.Placed placed : SolidClientState.placed(level)) {
                for (final Features.Face f : facesOf(level, placed.solid().id())) {
                    if (f.triangles().isEmpty() || pointFaceDistance(p, f) > 5.0e-2) {
                        continue;
                    }
                    if (f.area() < bestArea) {
                        bestArea = f.area();
                        best = f;
                    }
                }
            }
        }
        if (best == null && FACE_WARNED.add(tp.hashCode())) {
            // 诊断：把"最近的面离这个点多远"打出来 —— 一眼区分是坐标空间对不上
            //（距离几十/上万）还是只是容差太紧（距离 0.01~0.05）。
            double minD = Double.MAX_VALUE;
            String minSolid = "-";
            int placedCount = 0;
            int faceCount = 0;
            for (final Solid.Placed placed : SolidClientState.placed(level)) {
                if (!placed.solid().body().equals(bodyId)) {
                    continue;
                }
                placedCount++;
                for (final Features.Face f : facesOf(level, placed.solid().id())) {
                    faceCount++;
                    final double d = pointFaceDistance(p, f);
                    if (d >= 0 && d < minD) {
                        minD = d;
                        minSolid = placed.solid().id().toString().substring(0, 8);
                    }
                }
            }
            SablestopNow.LOGGER.info(
                    "[trigger] face not found body={} solid={} face={} point={}"
                            + " placed={} faces={} minDist={} minSolid={}",
                    bodyId, solidId, faceId,
                    String.format(java.util.Locale.ROOT, "%.2f,%.2f,%.2f",
                            p.x, p.y, p.z),
                    placedCount, faceCount,
                    minD == Double.MAX_VALUE ? "n/a"
                            : String.format(java.util.Locale.ROOT, "%.5f", minD),
                    minSolid);
        }
        return best;
    }

    /** 某个实体的面列表（带缓存，网格对象换了就重建）。 */
    private static List<Features.Face> facesOf(final Level level, final UUID solidId) {
        for (final Solid.Placed placed : SolidClientState.placed(level)) {
            if (!placed.solid().id().equals(solidId)) {
                continue;
            }
            Object[] entry = FACE_CACHE.get(solidId);
            if (entry == null || entry[0] != placed.mesh()) {
                final Features.Graph graph = Features.ofMeshCached(placed.solid().id(), placed.mesh());
                entry = new Object[] {placed.mesh(),
                        graph == null ? List.<Features.Face>of() : graph.faces()};
                FACE_CACHE.put(solidId, entry);
            }
            @SuppressWarnings("unchecked")
            final List<Features.Face> faces = (List<Features.Face>) entry[1];
            return faces;
        }
        return List.of();
    }

    /** 点到面（三角形集合）的最近距离。 */
    private static double pointFaceDistance(final Vector3d p, final Features.Face face) {
        double best = Double.MAX_VALUE;
        for (final Vector3d[] tri : face.triangles()) {
            if (tri == null || tri.length < 3) {
                continue;
            }
            best = Math.min(best, pointTriangleDistance(p, tri[0], tri[1], tri[2]));
        }
        return best == Double.MAX_VALUE ? -1.0 : best;
    }

    /** 点到三角形的最近距离（Ericson 5.1.5）。 */
    private static double pointTriangleDistance(final Vector3d p, final Vector3d a,
                                                final Vector3d b, final Vector3d c) {
        final Vector3d ab = new Vector3d(b).sub(a);
        final Vector3d ac = new Vector3d(c).sub(a);
        final Vector3d ap = new Vector3d(p).sub(a);
        final double d1 = ab.dot(ap);
        final double d2 = ac.dot(ap);
        if (d1 <= 0 && d2 <= 0) return ap.length();
        final Vector3d bp = new Vector3d(p).sub(b);
        final double d3 = ab.dot(bp);
        final double d4 = ac.dot(bp);
        if (d3 >= 0 && d4 <= d3) return bp.length();
        final double vc = d1 * d4 - d3 * d2;
        if (vc <= 0 && d1 >= 0 && d3 <= 0) {
            final double v = d1 / (d1 - d3);
            return new Vector3d(a).fma(v, ab).sub(p).length();
        }
        final Vector3d cp = new Vector3d(p).sub(c);
        final double d5 = ab.dot(cp);
        final double d6 = ac.dot(cp);
        if (d6 >= 0 && d5 <= d6) return cp.length();
        final double vb = d5 * d2 - d1 * d6;
        if (vb <= 0 && d2 >= 0 && d6 <= 0) {
            final double w = d2 / (d2 - d6);
            return new Vector3d(a).fma(w, ac).sub(p).length();
        }
        final double va = d3 * d6 - d5 * d4;
        if (va <= 0 && (d4 - d3) >= 0 && (d5 - d6) >= 0) {
            final double w = (d4 - d3) / ((d4 - d3) + (d5 - d6));
            return new Vector3d(b).fma(w, new Vector3d(c).sub(b)).sub(p).length();
        }
        final double denom = 1.0 / (va + vb + vc);
        final double v = vb * denom;
        final double w = vc * denom;
        return new Vector3d(a).fma(v, ab).fma(w, ac).sub(p).length();
    }

    /** 射线打这个面：返回最近命中距离（>maxDist 或没打中返回 -1）。 */
    private static double rayFace(final Vec3 eye, final Vec3 look, final Pose3dc pose,
                                  final Features.Face face, final double maxDist,
                                  @Nullable final org.joml.Matrix4d anim) {
        double best = Double.MAX_VALUE;
        for (final Vector3d[] tri : face.triangles()) {
            if (tri == null || tri.length < 3) {
                continue;
            }
            final Vector3d l0 = anim == null ? tri[0]
                    : anim.transformPosition(new Vector3d(tri[0]));
            final Vector3d l1 = anim == null ? tri[1]
                    : anim.transformPosition(new Vector3d(tri[1]));
            final Vector3d l2 = anim == null ? tri[2]
                    : anim.transformPosition(new Vector3d(tri[2]));
            final Vec3 a = toWorldVec(pose, l0);
            final Vec3 b = toWorldVec(pose, l1);
            final Vec3 c = toWorldVec(pose, l2);
            final double t = rayTriangle(eye, look, a, b, c);
            if (t > 1.0e-4 && t < best) {
                best = t;
            }
        }
        if (best == Double.MAX_VALUE || best > maxDist) {
            return -1.0;
        }
        // 命中点也必须在可触及范围内（与距离判定口径一致）
        return best;
    }

    /** Möller–Trumbore（双面）。 */
    private static double rayTriangle(final Vec3 o, final Vec3 d, final Vec3 a,
                                      final Vec3 b, final Vec3 c) {
        final Vec3 e1 = b.subtract(a);
        final Vec3 e2 = c.subtract(a);
        final Vec3 p = d.cross(e2);
        final double det = e1.dot(p);
        if (Math.abs(det) < 1.0e-9) {
            return -1.0;
        }
        final double inv = 1.0 / det;
        final Vec3 t = o.subtract(a);
        final double u = t.dot(p) * inv;
        if (u < 0.0 || u > 1.0) {
            return -1.0;
        }
        final Vec3 q = t.cross(e1);
        final double v = d.dot(q) * inv;
        if (v < 0.0 || u + v > 1.0) {
            return -1.0;
        }
        return e2.dot(q) * inv;
    }

    private static Vec3 toWorld(final Pose3dc pose, final double x, final double y,
                                final double z) {
        final Vector3d w = pose.transformPosition(new Vector3d(x, y, z), new Vector3d());
        return new Vec3(w.x, w.y, w.z);
    }

    /** 先过动画矩阵（attachedTriggers 的复合），再过 sublevel pose。 */
    private static Vec3 toWorld(final Pose3dc pose, @Nullable final org.joml.Matrix4d anim,
                                final double x, final double y, final double z) {
        if (anim == null) {
            return toWorld(pose, x, y, z);
        }
        final Vector3d p = anim.transformPosition(new Vector3d(x, y, z));
        return toWorld(pose, p.x, p.y, p.z);
    }

    private static Vec3 toWorldVec(final Pose3dc pose, final Vector3d v) {
        return toWorld(pose, v.x, v.y, v.z);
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
        final VertexConsumer vc = buffers.getBuffer(
                net.minecraft.client.renderer.RenderType.lines());
        final boolean editing = ModelMode.isOn();
        final double anim = expandProgress();
        if (dev.ryanhcode.sable.api.sublevel.SubLevelContainer.getContainer(level)
                instanceof final dev.ryanhcode.sable.api.sublevel.ClientSubLevelContainer c) {
            for (final ClientSubLevel sub : c.getAllSubLevels()) {
                if (sub.isRemoved() || sub.renderPose() == null) {
                    continue;
                }
                for (final com.ovo.sablestopnow.part.PartInstance instance
                        : com.ovo.sablestopnow.client.part.ClientPartInstances
                                .renderableOfBody(level, sub.getUniqueId())) {
                    final Pose3dc rp = com.ovo.sablestopnow.client.part.ClientPartInstances
                            .pose(sub.renderPose(), instance);
                    for (final Solid solid : SolidClientState.ofPart(instance.partId())) {
                        final Solid.Shape.TriggerPoint tp = solid.trigger();
                        if (tp == null) {
                            continue;
                        }
                        final boolean active = solid.id().equals(activeId)
                                && java.util.Objects.equals(instance.id(), activeInstanceId);
                        // 编辑时全画（白色、静态）；正常游玩只画命中的那一个
                        if (!editing && !active) {
                            continue;
                        }
                        final org.joml.Matrix4d animM =
                                com.ovo.sablestopnow.anim.AnimationClientState.attachedMatrix(
                                        instance.id(), solid.id(), true);
                        // 半径模式（或编辑时）：圆的展开动画
                        if (editing || activeByRadius || !activeByFace) {
                            final double grow = active ? 0.35 + 0.65 * anim : 1.0;
                            final double r = Math.max(0.02, tp.radius() * grow);
                            final int a = active ? (int) (80 + 175 * anim) : 200;
                            drawCircle(vc, pose, cam, rp, tp, r, 1.0f, 1.0f, 1.0f, a, animM);
                            drawCross(vc, pose, cam, rp, tp, 0.12, 1.0f, 1.0f, 1.0f, a, animM);
                        }
                        // 面内触发：白色高亮这个面的边缘
                        if (active && activeByFace) {
                            final int alpha = (int) (120 + 135 * anim);
                            for (final double[] seg : activeFaceSegs) {
                                if (seg == null || seg.length < 6) {
                                    continue;
                                }
                                final Vec3 a = toWorld(rp, animM, seg[0], seg[1], seg[2]);
                                final Vec3 b = toWorld(rp, animM, seg[3], seg[4], seg[5]);
                                addLine(vc, pose, cam, a, b, 1.0f, 1.0f, 1.0f, alpha);
                            }
                        }
                    }
                }
            }
        }
        // 编辑时：**已落下但还没创建**的触发点也画白色圆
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
                            1.0f, 1.0f, 1.0f, 230, null);
                    drawCross(vc, pose, cam, sub.renderPose(), tmp, 0.12,
                            1.0f, 1.0f, 1.0f, 230, null);
                }
            }
        }
        buffers.endBatch(net.minecraft.client.renderer.RenderType.lines());
    }

    private static void drawCircle(final VertexConsumer vc, final PoseStack pose,
                                   final Vec3 cam, final Pose3dc rp,
                                   final Solid.Shape.TriggerPoint tp, final double r,
                                   final float red, final float green, final float blue,
                                   final int alpha, @Nullable final org.joml.Matrix4d anim) {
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
            final Vec3 p0 = toWorld(rp, anim,
                    tp.ox() + u.x * Math.cos(a0) * r + v.x * Math.sin(a0) * r,
                    tp.oy() + u.y * Math.cos(a0) * r + v.y * Math.sin(a0) * r,
                    tp.oz() + u.z * Math.cos(a0) * r + v.z * Math.sin(a0) * r);
            final Vec3 p1 = toWorld(rp, anim,
                    tp.ox() + u.x * Math.cos(a1) * r + v.x * Math.sin(a1) * r,
                    tp.oy() + u.y * Math.cos(a1) * r + v.y * Math.sin(a1) * r,
                    tp.oz() + u.z * Math.cos(a1) * r + v.z * Math.sin(a1) * r);
            addLine(vc, pose, cam, p0, p1, red, green, blue, alpha);
        }
    }

    private static void drawCross(final VertexConsumer vc, final PoseStack pose,
                                  final Vec3 cam, final Pose3dc rp,
                                  final Solid.Shape.TriggerPoint tp, final double t,
                                  final float red, final float green, final float blue,
                                  final int alpha, @Nullable final org.joml.Matrix4d anim) {
        final Vec3 c = toWorld(rp, anim, tp.ox(), tp.oy(), tp.oz());
        final Vector3d localN = com.ovo.sablestopnow.anim.AnimationMath.transformNormal(
                anim, new Vector3d(tp.nx(), tp.ny(), tp.nz()));
        final Vector3d n = rp.transformNormal(localN, new Vector3d()).normalize();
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
        vc.addVertex(pose.last(), (float) (a.x - cam.x), (float) (a.y - cam.y),
                        (float) (a.z - cam.z))
                .setColor(red, green, blue, alpha / 255.0f)
                .setNormal(pose.last(), nx / len, ny / len, nz / len);
        vc.addVertex(pose.last(), (float) (b.x - cam.x), (float) (b.y - cam.y),
                        (float) (b.z - cam.z))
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
        event.getGuiGraphics().drawString(mc.font, label,
                w / 2 + 12, h / 2 - 10, 0xFFFFFFFF, true);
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
