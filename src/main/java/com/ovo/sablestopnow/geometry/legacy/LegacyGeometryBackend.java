package com.ovo.sablestopnow.geometry.legacy;

import com.ovo.sablestopnow.geometry.api.BackendInfo;
import com.ovo.sablestopnow.geometry.api.FilletPreviewSpec;
import com.ovo.sablestopnow.geometry.api.ModelGeometryBackend;
import com.ovo.sablestopnow.geometry.eval.FeatureEvaluator;
import com.ovo.sablestopnow.sketch.Extrude;
import com.ovo.sablestopnow.sketch.Revolve;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidMesh;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * S1 的旧几何后端：直接调用现有 {@code Solid}/{@code Csg}/{@code Manifold}
 * 实现，不改变任何算法、参数或结果。
 *
 * <p>它是迁移期唯一被允许接触 {@code geometry.legacy} 类的生产入口（另一个过渡
 * 例外是 {@code Solid} 内部的几何实现，S2 拆出 FeatureEvaluator 后移除）。
 */
public final class LegacyGeometryBackend implements ModelGeometryBackend {

    private static final BackendInfo INFO = new BackendInfo(
            "legacy", "csg+manifold+fillet", "1.0", true);

    @Override
    public BackendInfo info() {
        return INFO;
    }

    @Override
    public List<Solid.Placed> placeAll(final Collection<Solid> solids, final Collection<Sketch> sketches) {
        return Solid.placeAll(solids, sketches);
    }

    @Override
    public List<Solid.SelectedEval> evaluateSelected(final Collection<Solid> solids,
                                                     final Collection<Sketch> sketches,
                                                     final Collection<UUID> selectedIds) {
        return FeatureEvaluator.evaluateSelected(solids, sketches, selectedIds);
    }

    @Override
    @Nullable
    public double[] featureBounds(final Solid solid, final Collection<Solid> bodySolids,
                                  final Collection<Sketch> sketches) {
        if (solid == null) {
            return null;
        }
        final Sketch sk = solid.resolve(sketches);
        if (sk == null) {
            return null;
        }
        SolidMesh.Mesh mesh = null;
        if (solid.shape() instanceof final Solid.Shape.Cut cut) {
            mesh = SolidMesh.build(sk, cut.params());
        } else if (solid.shape() instanceof final Solid.Shape.RevolutionCut rc) {
            mesh = Revolve.mesh(sk, rc.params());
        } else if (solid.shape() instanceof Solid.Shape.Fillet) {
            final Map<UUID, Solid> byId = new HashMap<>();
            for (final Solid s : bodySolids) {
                byId.put(s.id(), s);
            }
            double[] out = null;
            for (final double[] b : solid.filletBoxes(byId)) {
                if (out == null) {
                    out = new double[] {b[0], b[1], b[2], b[3], b[4], b[5]};
                } else {
                    out[0] = Math.min(out[0], b[0]);
                    out[1] = Math.min(out[1], b[1]);
                    out[2] = Math.min(out[2], b[2]);
                    out[3] = Math.max(out[3], b[3]);
                    out[4] = Math.max(out[4], b[4]);
                    out[5] = Math.max(out[5], b[5]);
                }
            }
            return out;
        } else {
            mesh = solid.mesh(sk);
        }
        if (mesh == null || mesh.isEmpty()) {
            return null;
        }
        return CsgMesh.bounds(CsgMesh.fromMesh(mesh, null));
    }

    @Override
    @Nullable
    public List<double[][]> triangulateContours(final List<double[]> contours) {
        return ManifoldBridge.triangulateContours(contours);
    }

    @Override
    @Nullable
    public List<List<double[]>> unionContours(final List<double[]> contours) {
        return ManifoldBridge.unionContours(contours);
    }

    @Override
    @Nullable
    public SolidMesh.Mesh revolveContours(final List<double[]> contours, final int segments,
                                          final double degrees) {
        return ManifoldBridge.revolve(contours, segments, degrees);
    }

    @Override
    @Nullable
    public double[] filletEdgeInfo(final SolidMesh.Mesh mesh, final Vector3dc a, final Vector3dc b) {
        return FilletCutter.edgeInfo(mesh, a, b);
    }

    @Override
    @Nullable
    public Vector3d[] filletFaceNormals(final SolidMesh.Mesh mesh, final Vector3dc a, final Vector3dc b) {
        return FilletCutter.faceNormals(mesh, a, b);
    }

    @Override
    public int filletQuadrant(final Predicate<Vector3d> inside, final Vector3d a, final Vector3d b,
                              final Vector3d n1, final Vector3d n2, final double radius,
                              final double[] quadrantData) {
        return Solid.filletQuadrant(inside, a, b, n1, n2, radius, quadrantData);
    }

    @Override
    public List<Vector3d[]> filletPreviewTriangles(final FilletPreviewSpec spec) {
        if (spec.points() == null || spec.points().isEmpty()) {
            return List.of();
        }
        final Vector3d n1 = spec.n1() == null ? new Vector3d(0, 1, 0) : spec.n1();
        final Vector3d n2 = spec.n2() == null ? new Vector3d(1, 0, 0) : spec.n2();
        if (spec.chain()) {
            final Vector3d first = spec.points().get(0);
            final Vector3d second = spec.points().size() > 1 ? spec.points().get(1) : first;
            final Vector3d tangent = new Vector3d(second).sub(first);
            final int q2 = FilletCutter.sweepQ2(n1, n2, tangent, spec.quadrant2());
            final FilletCutter.Runout runout = FilletCutter.runoutProfile(
                    spec.points(), spec.radius(), spec.taperStart(), spec.taperEnd());
            return FilletCutter.sweep(runout.points, n1, runout.radii, spec.quadrant1(), q2);
        }
        if (spec.points().size() < 2) {
            return List.of();
        }
        final Vector3d m1 = new Vector3d(n1).mul(-spec.quadrant1());
        final Vector3d m2 = new Vector3d(n2).mul(-spec.quadrant2());
        return FilletCutter.prism(spec.points().get(0), spec.points().get(1), m1, m2, spec.radius());
    }
}
