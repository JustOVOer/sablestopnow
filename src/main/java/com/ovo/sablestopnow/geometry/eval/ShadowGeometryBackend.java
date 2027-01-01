package com.ovo.sablestopnow.geometry.eval;

import com.ovo.sablestopnow.geometry.api.BackendInfo;
import com.ovo.sablestopnow.geometry.api.FilletPreviewSpec;
import com.ovo.sablestopnow.geometry.api.ModelGeometryBackend;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidMesh;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * S5 双后端影子模式：始终以 {@code primary}（通常是 legacy）的结果渲染，
 * 同时用 {@code candidate}（SmlibGeometryBackend）再算一遍并比较，只记录差异。
 *
 * <p>这是开发/测试开关（{@code -Dsablestopnow.geometry.backend=shadow}），
 * 不改变渲染结果，也不改变存档格式。比较项：Placed 数量、view id/index/shape 类、
 * 网格体积（相对差 > 1e-5）、网格包围盒（各轴 > 1e-4）。候选后端抛错时只记录并
 * 返回主后端结果。
 */
public final class ShadowGeometryBackend implements ModelGeometryBackend, AutoCloseable {

    private static final double VOLUME_REL_TOL = 1.0e-5;
    private static final double BBOX_TOL = 1.0e-4;
    private static final int MAX_LOGS = 100;

    private final ModelGeometryBackend primary;
    private final ModelGeometryBackend candidate;
    private final Consumer<String> logger;
    private final AtomicInteger logged = new AtomicInteger();

    public ShadowGeometryBackend(final ModelGeometryBackend primary,
                                 final ModelGeometryBackend candidate,
                                 final Consumer<String> logger) {
        this.primary = primary;
        this.candidate = candidate;
        this.logger = logger == null ? message -> { } : logger;
    }

    @Override
    public BackendInfo info() {
        return primary.info();
    }

    @Override
    public List<Solid.Placed> placeAll(final Collection<Solid> solids,
                                       final Collection<Sketch> sketches) {
        final List<Solid.Placed> result = primary.placeAll(solids, sketches);
        try {
            final List<Solid.Placed> shadow = candidate.placeAll(solids, sketches);
            compare(result, shadow);
        } catch (final Throwable error) {
            log("candidate placeAll failed: " + error);
        }
        return result;
    }

    private void compare(final List<Solid.Placed> expected, final List<Solid.Placed> actual) {
        if (expected.size() != actual.size()) {
            log("Placed count primary=" + expected.size() + " candidate=" + actual.size());
        }
        final int n = Math.min(expected.size(), actual.size());
        for (int i = 0; i < n; i++) {
            final Solid.Placed a = expected.get(i);
            final Solid.Placed b = actual.get(i);
            final String tag = "[" + i + "] ";
            if (!a.solid().id().equals(b.solid().id())) {
                log(tag + "solid id primary=" + a.solid().id() + " candidate=" + b.solid().id());
            }
            if (a.solid().index() != b.solid().index()) {
                log(tag + "index primary=" + a.solid().index()
                        + " candidate=" + b.solid().index());
            }
            if (!a.solid().shape().getClass().equals(b.solid().shape().getClass())) {
                log(tag + "shape class primary=" + a.solid().shape().getClass().getSimpleName()
                        + " candidate=" + b.solid().shape().getClass().getSimpleName());
            }
            final double va = meshVolume(a.mesh());
            final double vb = meshVolume(b.mesh());
            final double rel = Math.abs(va - vb) / Math.max(1.0, Math.max(va, vb));
            if (rel > VOLUME_REL_TOL) {
                log(tag + "volume primary=" + va + " candidate=" + vb + " rel=" + rel);
            }
            final double[] ba = meshBounds(a.mesh());
            final double[] bb = meshBounds(b.mesh());
            if (ba == null || bb == null) {
                if (ba != bb) {
                    log(tag + "mesh presence differs");
                }
                continue;
            }
            for (int k = 0; k < 6; k++) {
                if (Math.abs(ba[k] - bb[k]) > BBOX_TOL) {
                    log(tag + "bbox primary=" + java.util.Arrays.toString(ba)
                            + " candidate=" + java.util.Arrays.toString(bb));
                    break;
                }
            }
        }
    }

    private void log(final String message) {
        final int n = logged.incrementAndGet();
        if (n <= MAX_LOGS) {
            logger.accept(message);
        } else if (n == MAX_LOGS + 1) {
            logger.accept("additional shadow mismatch logs suppressed");
        }
    }

    @Nullable
    private static double[] meshBounds(@Nullable final SolidMesh.Mesh mesh) {
        if (mesh == null || mesh.isEmpty()) {
            return null;
        }
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;
        for (final SolidMesh.Vertex v : mesh.vertices()) {
            final Vector3d p = v.position();
            minX = Math.min(minX, p.x);
            minY = Math.min(minY, p.y);
            minZ = Math.min(minZ, p.z);
            maxX = Math.max(maxX, p.x);
            maxY = Math.max(maxY, p.y);
            maxZ = Math.max(maxZ, p.z);
        }
        return new double[] {minX, minY, minZ, maxX, maxY, maxZ};
    }

    private static double meshVolume(@Nullable final SolidMesh.Mesh mesh) {
        if (mesh == null || mesh.isEmpty()) {
            return 0.0;
        }
        double volume = 0.0;
        final int[] idx = mesh.indices();
        for (int i = 0; i + 2 < idx.length; i += 3) {
            final Vector3d a = mesh.vertices().get(idx[i]).position();
            final Vector3d b = mesh.vertices().get(idx[i + 1]).position();
            final Vector3d c = mesh.vertices().get(idx[i + 2]).position();
            volume += new Vector3d(a).dot(new Vector3d(b).cross(c)) / 6.0;
        }
        return Math.abs(volume);
    }

    // ------------------------------------------------------------------
    // 应用层门面其余方法：影子模式不参与，直接走主后端
    // ------------------------------------------------------------------

    @Override
    public List<Solid.SelectedEval> evaluateSelected(final Collection<Solid> solids,
                                                     final Collection<Sketch> sketches,
                                                     final Collection<UUID> selectedIds) {
        return primary.evaluateSelected(solids, sketches, selectedIds);
    }

    @Override
    @Nullable
    public double[] featureBounds(final Solid solid, final Collection<Solid> bodySolids,
                                  final Collection<Sketch> sketches) {
        return primary.featureBounds(solid, bodySolids, sketches);
    }

    @Override
    @Nullable
    public List<double[][]> triangulateContours(final List<double[]> contours) {
        return primary.triangulateContours(contours);
    }

    @Override
    @Nullable
    public List<List<double[]>> unionContours(final List<double[]> contours) {
        return primary.unionContours(contours);
    }

    @Override
    @Nullable
    public SolidMesh.Mesh revolveContours(final List<double[]> contours, final int segments,
                                          final double degrees) {
        return primary.revolveContours(contours, segments, degrees);
    }

    @Override
    @Nullable
    public double[] filletEdgeInfo(final SolidMesh.Mesh mesh, final Vector3dc a, final Vector3dc b) {
        return primary.filletEdgeInfo(mesh, a, b);
    }

    @Override
    @Nullable
    public Vector3d[] filletFaceNormals(final SolidMesh.Mesh mesh, final Vector3dc a, final Vector3dc b) {
        return primary.filletFaceNormals(mesh, a, b);
    }

    @Override
    public int filletQuadrant(final Predicate<Vector3d> inside, final Vector3d a, final Vector3d b,
                              final Vector3d n1, final Vector3d n2, final double radius,
                              final double[] quadrantData) {
        return primary.filletQuadrant(inside, a, b, n1, n2, radius, quadrantData);
    }

    @Override
    public List<Vector3d[]> filletPreviewTriangles(final FilletPreviewSpec spec) {
        return primary.filletPreviewTriangles(spec);
    }

    @Override
    public void close() {
        try {
            if (primary instanceof AutoCloseable closeable) {
                closeable.close();
            }
        } catch (final Exception ignored) {
            // Best-effort.
        }
        try {
            if (candidate instanceof AutoCloseable closeable) {
                closeable.close();
            }
        } catch (final Exception ignored) {
            // Best-effort.
        }
    }
}
