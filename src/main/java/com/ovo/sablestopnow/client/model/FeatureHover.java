package com.ovo.sablestopnow.client.model;

import com.ovo.sablestopnow.client.part.ClientPartInstances;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.sketch.Features;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidClientState;
import dev.ryanhcode.sable.api.sublevel.ClientSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * **模型视图下的"面 / 棱 / 点"悬停拾取** ✓（需求：鼠标能选到面、棱、点，并都有预览高亮）。
 *
 * <p>拾取顺序按"越具体越优先"：**点 → 棱 → 面** ✓
 * （都基于**同一个**最近命中面：先找到面，再判断光标离这个面的顶点/棱有多近 ✓）
 *
 * <p>命中的几何会**预先换算到世界坐标**并存下来 ⇒ 渲染侧只要 `world - cameraPos` 就能画 ✓
 * （不用在渲染线程里再拿一遍 pose，也就不会和实体的 pose 漂移 ✓）
 */
public final class FeatureHover {

    private FeatureHover() {
    }

    /** 当前悬停到的东西。 */
    public enum Kind {
        /** 什么都没指到 ✓ */
        NONE,
        /** 一个面 ✓（可作草图基准面） */
        FACE,
        /** 一条棱 ✓ */
        EDGE,
        /** 一个顶点 ✓ */
        VERTEX,
    }

    /**
     * 一次命中的结果 ✓。
     *
     * @param localCenter 面质心（**实体局部坐标** ✓ 建基准面用）
     * @param localU      面内**最长直线边**的单位方向（**局部** ✓ 基准面的 axisU）
     * @param face        命中的面（含局部三角形的边界/棱/顶点）
     * @param index       命中 EDGE/VERTEX 时的序号（相对该面），FACE 时为 -1
     * @param worldTris   面的三角形（世界坐标，渲染填充用）
     * @param worldSegs   面的边界直线段（世界坐标）
     * @param worldVerts  面的顶点（世界坐标）
     * @param hotSegs     **整条棱**的线段（世界坐标）：曲线棱 = 整条弧的折线，
     *                    悬停时整条高亮（而不是只亮被点中的那一小段）✓
     */
    public record Hit(UUID body, UUID solidId, Features.Face face, Kind kind, int index,
                      Vector3d localHit, Vector3d localCenter, Vector3d localNormal, Vector3d localU,
                      List<Vec3[]> worldTris, List<Vec3[]> worldSegs, List<Vec3> worldVerts,
                      List<Vec3[]> hotSegs, double distance,
                      UUID instanceId, UUID partId) {
    }

    @Nullable
    private static Hit hit;

    @Nullable
    public static Hit get() {
        return hit;
    }

    public static void clear() {
        hit = null;
    }

    /** 每帧更新（开销：每个实体几百~几千三角形，够快 ✓；不建特征图就立即返回 ✓）。 */
    public static void update(final Minecraft mc) {
        hit = null;
        if (mc == null || mc.level == null) {
            return;
        }
        final Level level = mc.level;
        final Vec3 from = ModelCamera.rayOrigin(mc);
        final Vec3 dir = ModelCamera.rayDirection(mc);
        if (from == null || dir == null) {
            return;
        }
        // P3.1：零件编辑空间没有真实物理结构；定义几何以恒等位姿画在原点，
        // 悬停拾取必须走同一条 ray → face 逻辑，否则进入零件空间后鼠标移上去没高亮。
        if (com.ovo.sablestopnow.client.part.ClientPartEditContext.isPartSpace()) {
            final UUID defId = com.ovo.sablestopnow.client.part.ClientPartEditContext.activeDefinition();
            if (defId == null) {
                return;
            }
            final List<Solid.Placed> placed = SolidClientState.placedOfPart(level, defId);
            if (placed.isEmpty()) {
                return;
            }
            final Pose3dc pose = com.ovo.sablestopnow.client.SketchClient.poseForRenderBody(null);
            if (pose == null) {
                return;
            }
            final Vector3d localFrom = new Vector3d(from.x, from.y, from.z);
            final Vector3d localDir = new Vector3d(dir.x, dir.y, dir.z).normalize();
            double bestT = Double.MAX_VALUE;
            Hit best = null;
            for (final Solid.Placed p : placed) {
                final Features.Graph graph = Features.of(p);
                for (final Features.Face face : graph.faces()) {
                    for (final Vector3d[] tri : face.triangles()) {
                        final double t = rayTriangle(localFrom, localDir, tri[0], tri[1], tri[2]);
                        if (t > 0 && t < bestT) {
                            bestT = t;
                            best = makeHit(defId, defId, defId, p.solid().id(), face, pose,
                                    localFrom, localDir, from, t);
                        }
                    }
                }
            }
            hit = best;
            return;
        }
        if (!(SubLevelContainer.getContainer(level) instanceof final ClientSubLevelContainer container)) {
            return;
        }
        if (SolidClientState.in(level.dimension().location()).isEmpty()) {
            return;
        }

        double bestT = Double.MAX_VALUE;
        Hit best = null;
        for (final ClientSubLevel sub : container.getAllSubLevels()) {
            final Pose3dc bodyPose = sub.renderPose();
            if (bodyPose == null) {
                continue;
            }
            final UUID bodyId = sub.getUniqueId();
            for (final PartInstance instance
                    : ClientPartInstances.renderableOfBody(level, bodyId)) {
                final List<Solid.Placed> placed =
                        SolidClientState.placedOfPart(level, instance.partId());
                if (placed.isEmpty()) {
                    continue;
                }
                final Pose3dc pose = ClientPartInstances.pose(bodyPose, instance);
                final Vector3d localFrom = pose.transformPositionInverse(
                        new Vector3d(from.x, from.y, from.z), new Vector3d());
                final Vector3d farWorld = new Vector3d(from.x + dir.x * 512.0,
                        from.y + dir.y * 512.0, from.z + dir.z * 512.0);
                final Vector3d localFar = pose.transformPositionInverse(farWorld, new Vector3d());
                final Vector3d localDir = localFar.sub(localFrom).normalize();
                for (final Solid.Placed p : placed) {
                    final Features.Graph graph = Features.of(p);
                    for (final Features.Face face : graph.faces()) {
                        // ★ 曲面也要能**整体高亮** ✓（用户实测"曲面没有整体高亮"✗）
                        //   能不能当基准面由 chooseModelFace 再判 ✓（那里只认 planar ✓）
                        for (final Vector3d[] tri : face.triangles()) {
                            final double t = rayTriangle(localFrom, localDir, tri[0], tri[1], tri[2]);
                            if (t > 0 && t < bestT) {
                                bestT = t;
                                best = makeHit(bodyId, instance.id(), instance.partId(),
                                        p.solid().id(), face, pose, localFrom, localDir, from, t);
                            }
                        }
                    }
                }
            }
        }
        hit = best;
    }

    /** 命中后的分类（点 → 棱 → 面）与世界坐标缓存 ✓。 */
    private static Hit makeHit(final UUID bodyId, final UUID instanceId, final UUID partId,
                               final UUID solidId, final Features.Face face, final Pose3dc pose,
                               final Vector3d localFrom, final Vector3d localDir, final Vec3 from,
                               final double t) {
        final Vector3d localHit = localFrom.fma(t, localDir, new Vector3d());
        final double dist = Math.sqrt(Math.pow(from.x - pose.position().x(), 2)
                + Math.pow(from.y - pose.position().y(), 2)
                + Math.pow(from.z - pose.position().z(), 2));
        final double vertexTol = Math.max(0.05, dist * 0.015);
        final double edgeTol = Math.max(0.035, dist * 0.010);

        // 顶点优先 ✓
        int vertIndex = -1;
        double bestVert = vertexTol;
        final List<Vector3d> localVerts = new ArrayList<>();
        for (final double[] seg : face.segments()) {
            localVerts.add(new Vector3d(seg[0], seg[1], seg[2]));
            localVerts.add(new Vector3d(seg[3], seg[4], seg[5]));
        }
        for (int i = 0; i < localVerts.size(); i++) {
            final double d = localVerts.get(i).distance(localHit);
            if (d < bestVert) {
                bestVert = d;
                vertIndex = i;
            }
        }
        int edgeIndex = -1;
        double bestEdge = edgeTol;
        for (int i = 0; i < face.segments().size(); i++) {
            final double[] s = face.segments().get(i);
            final double d = distToSeg(localHit, s);
            if (d < bestEdge) {
                bestEdge = d;
                edgeIndex = i;
            }
        }
        // ★ 曲线棱：离散弧上每个接头都"是个顶点"，但它不是真正的角 ⇒
        //   否则鼠标停在弧上永远判成 VERTEX（渲染画成十字）⇒ 用户实测"移过去还是叉、
        //   但点一下能选中"。判据：该顶点处**任意两条相邻段**的转角是否够大。
        if (vertIndex >= 0 && !isRealCorner(face.segments(), localVerts.get(vertIndex))) {
            vertIndex = -1;
        }
        final Kind kind = vertIndex >= 0 ? Kind.VERTEX : (edgeIndex >= 0 ? Kind.EDGE : Kind.FACE);
        // 世界坐标缓存（渲染直接用 ✓）
        final List<Vec3[]> worldTris = new ArrayList<>(face.triangles().size());
        for (final Vector3d[] tri : face.triangles()) {
            worldTris.add(new Vec3[] {toWorld(pose, tri[0]), toWorld(pose, tri[1]),
                    toWorld(pose, tri[2])});
        }
        final List<Vec3[]> worldSegs = new ArrayList<>(face.segments().size());
        for (final double[] s : face.segments()) {
            worldSegs.add(new Vec3[] {
                    toWorld(pose, new Vector3d(s[0], s[1], s[2])),
                    toWorld(pose, new Vector3d(s[3], s[4], s[5]))});
        }
        final List<Vec3> worldVerts = new ArrayList<>(localVerts.size());
        for (final Vector3d v : localVerts) {
            worldVerts.add(toWorld(pose, v));
        }

        // 基准面的 axisU：面内**最长**的直线边方向 ✓（让参考线是水平/竖直的 ✓）
        final Vector3d axisU = new Vector3d(1, 0, 0);
        double longest = 0;
        for (final double[] s : face.segments()) {
            final Vector3d d = new Vector3d(s[3] - s[0], s[4] - s[1], s[5] - s[2]);
            final double len = d.length();
            if (len > longest) {
                longest = len;
                axisU.set(d).normalize();
            }
        }
        final Vector3d normal = new Vector3d(face.normal());
        // 保证 u ⊥ n（数值上更稳）✓
        if (Math.abs(axisU.dot(normal)) > 1.0e-6) {
            axisU.fma(-axisU.dot(normal), normal).normalize();
        }
        // ★ 曲线棱：悬停要**整条弧**高亮（不是只亮被点中的 0.1 格小段）⇒
        //   用"直线棱/曲线棱"共用的判定把整条链取出来 ✓
        final List<Vec3[]> hotSegs = new ArrayList<>();
        if (edgeIndex >= 0 && kind != Kind.VERTEX) {
            final boolean[] curveFlag =
                    com.ovo.sablestopnow.sketch.ReferenceOutline.curveFlags(face.segments());
            final java.util.List<double[]> chain =
                    com.ovo.sablestopnow.sketch.EdgeChains.chainAt(face.segments(), curveFlag,
                            edgeIndex);
            for (final double[] s : chain) {
                hotSegs.add(new Vec3[] {
                        toWorld(pose, new Vector3d(s[0], s[1], s[2])),
                        toWorld(pose, new Vector3d(s[3], s[4], s[5]))});
            }
        }
        return new Hit(bodyId, solidId, face, kind, kind == Kind.VERTEX ? vertIndex : edgeIndex,
                new Vector3d(localHit), new Vector3d(face.origin()), normal, axisU,
                worldTris, worldSegs, worldVerts, hotSegs, dist, instanceId, partId);
    }

    private static Vec3 toWorld(final Pose3dc pose, final Vector3d local) {
        final Vector3d w = pose.transformPosition(local, new Vector3d());
        return new Vec3(w.x, w.y, w.z);
    }

    /**
     * 这个"顶点"是不是**真正的角** ✓（曲线离散接头不算）
     *
     * <p>在弧/样条的离散步里，每个接头都是网格顶点，但两侧段几乎共线 ⇒ 转角正弦很小。
     * 只要有一对相邻段的转角够大（正弦 &gt; 0.5）才算角 ⇒ 悬停时优先判 EDGE，
     * 而不是把整条弧都判成 VERTEX（用户实测"鼠标移过去还是叉"）✓
     */
    private static boolean isRealCorner(final List<double[]> segs, final Vector3d p) {
        if (segs == null || p == null) {
            return false;
        }
        final List<Vector3d> dirs = new ArrayList<>();
        for (final double[] s : segs) {
            final boolean atA = Math.abs(s[0] - p.x) < 2.0e-3
                    && Math.abs(s[1] - p.y) < 2.0e-3 && Math.abs(s[2] - p.z) < 2.0e-3;
            final boolean atB = Math.abs(s[3] - p.x) < 2.0e-3
                    && Math.abs(s[4] - p.y) < 2.0e-3 && Math.abs(s[5] - p.z) < 2.0e-3;
            if (!atA && !atB) {
                continue;
            }
            final Vector3d d = atA
                    ? new Vector3d(s[3] - s[0], s[4] - s[1], s[5] - s[2])
                    : new Vector3d(s[0] - s[3], s[1] - s[4], s[2] - s[5]);
            if (d.lengthSquared() < 1.0e-12) {
                continue;
            }
            dirs.add(d.normalize());
        }
        for (int i = 0; i < dirs.size(); i++) {
            for (int j = i + 1; j < dirs.size(); j++) {
                if (new Vector3d(dirs.get(i)).cross(dirs.get(j)).length() > 0.5) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 点到线段距离 ✓。 */
    private static double distToSeg(final Vector3d p, final double[] s) {
        final Vector3d a = new Vector3d(s[0], s[1], s[2]);
        final Vector3d b = new Vector3d(s[3], s[4], s[5]);
        final Vector3d ab = new Vector3d(b).sub(a);
        final double len2 = ab.lengthSquared();
        if (len2 < 1.0e-12) {
            return p.distance(a);
        }
        final double u = Math.max(0, Math.min(1, new Vector3d(p).sub(a).dot(ab) / len2));
        return p.distance(new Vector3d(a).fma(u, ab));
    }

    /** Möller–Trumbore（返回射线参数 t，未命中返回 -1 ✓）。 */
    private static double rayTriangle(final Vector3d o, final Vector3d d,
                                      final Vector3d a, final Vector3d b, final Vector3d c) {
        final Vector3d e1 = new Vector3d(b).sub(a);
        final Vector3d e2 = new Vector3d(c).sub(a);
        final Vector3d pv = new Vector3d(d).cross(e2);
        final double det = e1.dot(pv);
        if (Math.abs(det) < 1.0e-9) {
            return -1;
        }
        final double inv = 1.0 / det;
        final Vector3d tv = new Vector3d(o).sub(a);
        final double u = tv.dot(pv) * inv;
        if (u < -1.0e-6 || u > 1 + 1.0e-6) {
            return -1;
        }
        final Vector3d qv = new Vector3d(tv).cross(e1);
        final double v = new Vector3d(d).dot(qv) * inv;
        if (v < -1.0e-6 || u + v > 1 + 1.0e-6) {
            return -1;
        }
        return new Vector3d(e2).dot(qv) * inv;
    }
}
