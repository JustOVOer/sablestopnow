package com.ovo.sablestopnow.geometry.eval;

import com.ovo.sablestopnow.geometry.GeometryRuntime;
import com.ovo.sablestopnow.sketch.Extrude;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidMesh;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * 特征语义层（S2）：封装"选中哪些特征"与克隆预览的求值语义，几何内核只通过
 * {@link GeometryRuntime} 门面调用。
 *
 * <p>本轮先抽出 {@code evaluateSelected}（克隆 feature 子集）；完整
 * {@code placeAll} 的特征编排（切割 index 作用范围、圆角 EdgeRef 归属、镜像/阵列/
 * 克隆顺序）将在后续步骤迁入本类，届时 {@code Solid.placeAllLocked} 只保留兼容转发。
 */
public final class FeatureEvaluator {

    private FeatureEvaluator() {
    }

    /**
     * 上一次 evaluateSelected 的签名/结果（一次 CSG 很贵：左栏预览先算一遍，
     * 点创建后又要同一份几何，用同一签名复用）。
     */
    private static String selectedCacheSig = "";
    private static List<Solid.SelectedEval> selectedCache = List.of();

    /**
     * 只对选中的特征求值（克隆专用）。没有选中切割/圆角时直接取材料特征自己的几何；
     * 选中了切割/圆角时只把这些特征交给当前几何后端，不把未选特征带入。
     * 语义与旧 {@code Solid.evaluateSelected} 逐行一致。
     */
    public static List<Solid.SelectedEval> evaluateSelected(
            final Collection<Solid> solids,
            final Collection<Sketch> sketches,
            final Collection<UUID> selectedIds) {
        synchronized (Solid.EVAL_LOCK) {
            return evaluateSelectedLocked(solids, sketches, selectedIds);
        }
    }

    private static List<Solid.SelectedEval> evaluateSelectedLocked(
            final Collection<Solid> solids,
            final Collection<Sketch> sketches,
            final Collection<UUID> selectedIds) {
        if (solids == null || selectedIds == null || selectedIds.isEmpty()) {
            return List.of();
        }
        final StringBuilder sig = new StringBuilder();
        for (final Solid s : solids) {
            if (selectedIds.contains(s.id())) {
                sig.append(s.id()).append(':').append(s.hashCode()).append(';');
            }
        }
        for (final Sketch k : sketches) {
            sig.append(k.id()).append(':')
                    .append(java.util.Arrays.hashCode(k.variables())).append(':')
                    .append(k.constraints().size()).append(':')
                    .append(k.entities().size()).append(';');
        }
        final String sigNow = sig.toString();
        if (sigNow.equals(selectedCacheSig)) {
            return selectedCache;
        }
        final List<Solid> subset = new ArrayList<>();
        boolean needCsg = false;
        for (final Solid s : solids) {
            if (!selectedIds.contains(s.id())) {
                continue;
            }
            if (s.shape() instanceof Solid.Shape.Extrusion
                    || s.shape() instanceof Solid.Shape.Revolution) {
                subset.add(s);
            } else if (s.shape() instanceof Solid.Shape.Cut
                    || s.shape() instanceof Solid.Shape.RevolutionCut
                    || s.shape() instanceof Solid.Shape.Fillet) {
                subset.add(s);
                needCsg = true;
            }
        }
        // 切割源不在这里偷偷补材料：克隆切割应该把变换后的切割作用到原有目标上，
        // 而不是连目标一起复制。
        final List<Solid.SelectedEval> out = new ArrayList<>();
        if (!needCsg) {
            for (final Solid s : subset) {
                final Sketch sk = s.resolve(sketches);
                if (sk == null) {
                    continue;
                }
                final List<double[]> bx = s.boxes(sk);
                final List<Vector3d[]> ed = s.edges(sk);
                final SolidMesh.Mesh me = s.mesh(sk);
                out.add(new Solid.SelectedEval(s, bx, ed, me,
                        sk.plane() == null ? null : sk.plane().normal(),
                        selectedBounds(bx, ed, me)));
            }
            selectedCacheSig = sigNow;
            selectedCache = out;
            return out;
        }
        final long t0 = System.nanoTime();
        for (final Solid.Placed p : GeometryRuntime.backend().placeAll(subset, sketches)) {
            final Solid s = p.solid();
            if (s.shape() instanceof Solid.Shape.Extrusion
                    || s.shape() instanceof Solid.Shape.Revolution) {
                out.add(new Solid.SelectedEval(s, p.boxes(), p.edges(), p.mesh(),
                        p.planeNormal(), selectedBounds(p.boxes(), p.edges(), p.mesh())));
            }
        }
        final long ms = (System.nanoTime() - t0) / 1_000_000L;
        if (ms >= 100L) {
            Solid.trace("clone: evaluateSelected features=" + subset.size() + " ms=" + ms);
        }
        selectedCacheSig = sigNow;
        selectedCache = out;
        return out;
    }

    /** 实际包围盒：盒子分解优先；旋转体没有盒子分解 ⇒ 退回网格/线框顶点。 */
    @Nullable
    public static double[] selectedBounds(final List<double[]> boxes,
                                          final List<Vector3d[]> edges,
                                          final SolidMesh.Mesh mesh) {
        final double[] byBoxes = Extrude.bounds(boxes);
        if (byBoxes != null) {
            return byBoxes;
        }
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;
        boolean any = false;
        if (mesh != null && !mesh.isEmpty()) {
            for (final SolidMesh.Vertex v : mesh.vertices()) {
                final Vector3d p = v.position();
                minX = Math.min(minX, p.x);
                minY = Math.min(minY, p.y);
                minZ = Math.min(minZ, p.z);
                maxX = Math.max(maxX, p.x);
                maxY = Math.max(maxY, p.y);
                maxZ = Math.max(maxZ, p.z);
                any = true;
            }
        }
        if (!any) {
            for (final Vector3d[] e : edges) {
                for (final Vector3d p : e) {
                    minX = Math.min(minX, p.x);
                    minY = Math.min(minY, p.y);
                    minZ = Math.min(minZ, p.z);
                    maxX = Math.max(maxX, p.x);
                    maxY = Math.max(maxY, p.y);
                    maxZ = Math.max(maxZ, p.z);
                    any = true;
                }
            }
        }
        return any ? new double[] {minX, minY, minZ, maxX, maxY, maxZ} : null;
    }
}
