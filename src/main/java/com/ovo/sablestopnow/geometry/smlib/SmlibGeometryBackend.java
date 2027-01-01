package com.ovo.sablestopnow.geometry.smlib;

import com.ovo.sablestopnow.geometry.GeometryRuntime;
import com.ovo.sablestopnow.geometry.api.BackendInfo;
import com.ovo.sablestopnow.geometry.api.BakeResult;
import com.ovo.sablestopnow.geometry.api.BakeSpec;
import com.ovo.sablestopnow.geometry.api.BodyHandle;
import com.ovo.sablestopnow.geometry.api.BooleanOp;
import com.ovo.sablestopnow.geometry.api.EdgeSelector;
import com.ovo.sablestopnow.geometry.api.ExtrudeSpec;
import com.ovo.sablestopnow.geometry.api.FilletPreviewSpec;
import com.ovo.sablestopnow.geometry.api.Frame3;
import com.ovo.sablestopnow.geometry.api.GeometryKernel;
import com.ovo.sablestopnow.geometry.api.GeometryKernelException;
import com.ovo.sablestopnow.geometry.api.ModelGeometryBackend;
import com.ovo.sablestopnow.geometry.api.Profile2D;
import com.ovo.sablestopnow.geometry.api.RevolveSpec;
import com.ovo.sablestopnow.geometry.api.TessellationSpec;
import com.ovo.sablestopnow.geometry.api.TopologyInfo;
import com.ovo.sablestopnow.geometry.api.Vec2;
import com.ovo.sablestopnow.geometry.api.Vec3;
import com.ovo.sablestopnow.geometry.eval.FeatureEvaluator;
import com.ovo.sablestopnow.geometry.eval.GeometryOutputAdapter;
import com.ovo.sablestopnow.geometry.eval.GeometryTopologyCache;
import com.ovo.sablestopnow.sketch.Extrude;
import com.ovo.sablestopnow.sketch.Revolve;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchPlane;
import com.ovo.sablestopnow.sketch.SketchProfiles;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidCollision;
import com.ovo.sablestopnow.sketch.SolidMesh;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * S4 过渡实现：把**单材料体**（一个 Extrusion/Revolution + 可选 Cut/RevolutionCut/Fillet）
 * 交给 {@link GeometryKernel}（S3 SMLibKernel）求值，再适配成现有
 * {@link Solid.Placed}。
 *
 * <p>为保持迁移安全，这是显式 opt-in 的过渡后端：以下情况整体回退到
 * {@link GeometryRuntime#legacy()}，不在同一个 body 内混合两套来源：
 * <ul>
 *   <li>body 有多个材料、Mirror/Pattern/Clone 特征；</li>
 *   <li>草图缺失、精确轮廓为空、SMLib/sidecar 任意一步失败；</li>
 *   <li>多 body 调用中任意一个 body 不符合支持范围。</li>
 * </ul>
 * 盒代理暂由 SMLib 网格体素化生成，UV/面语义/拾取拓扑接入仍是 S4 的后续工作。
 */
public final class SmlibGeometryBackend implements ModelGeometryBackend, AutoCloseable {

    private final GeometryKernel kernel;

    public SmlibGeometryBackend(final GeometryKernel kernel) {
        this.kernel = kernel;
    }

    /** 启动外部/内嵌 sidecar 并返回过渡后端（调用方负责 close）。 */
    public static SmlibGeometryBackend open() {
        return new SmlibGeometryBackend(SmlibKernel.open());
    }

    @Override
    public BackendInfo info() {
        return kernel.info();
    }

    @Override
    public List<Solid.Placed> placeAll(final Collection<Solid> solids,
                                       final Collection<Sketch> sketches) {
        if (solids == null || solids.isEmpty()) {
            return List.of();
        }
        try {
            final List<Solid.Placed> result = evaluateWithKernel(solids, sketches);
            if (result != null) {
                return result;
            }
        } catch (final GeometryKernelException ignored) {
            // 整个调用回退 legacy；不能让一个不支持的 body 混进半套来源。
        }
        return GeometryRuntime.legacy().placeAll(solids, sketches);
    }

    /**
     * @return 成功返回各 body 的 Placed（可能为空表示全部是非材料特征）；
     *         {@code null} 表示该调用不受支持，应在调用方整体回退 legacy。
     */
    @Nullable
    private List<Solid.Placed> evaluateWithKernel(final Collection<Solid> solids,
                                                  final Collection<Sketch> sketches) {
        final Map<UUID, List<Solid>> byBody = new LinkedHashMap<>();
        for (final Solid solid : solids) {
            byBody.computeIfAbsent(solid.body(), ignored -> new ArrayList<>()).add(solid);
        }
        final List<Solid.Placed> out = new ArrayList<>();
        for (final List<Solid> bodySolids : byBody.values()) {
            final List<Solid.Placed> part = evaluateBody(bodySolids, sketches);
            if (part == null) {
                return null;
            }
            out.addAll(part);
        }
        return out;
    }

    /**
     * 支持范围：若干材料（Extrusion/Revolution）各自独立求值，可选 Cut/RevolutionCut
     *（只切 index 更小的材料）与 Fillet（按 EdgeRef.solidId 归属到具体材料）；
     * Mirror/Pattern/Clone 与其他几何特征触发整体回退。
     */
    @Nullable
    private List<Solid.Placed> evaluateBody(final List<Solid> bodySolids,
                                            final Collection<Sketch> sketches) {
        final List<Solid> materials = new ArrayList<>();
        final List<Solid> cuts = new ArrayList<>();
        final List<Solid> fillets = new ArrayList<>();
        for (final Solid solid : bodySolids) {
            if (solid.shape() instanceof Solid.Shape.Extrusion
                    || solid.shape() instanceof Solid.Shape.Revolution) {
                materials.add(solid);
            } else if (solid.shape() instanceof Solid.Shape.Cut
                    || solid.shape() instanceof Solid.Shape.RevolutionCut) {
                cuts.add(solid);
            } else if (solid.shape() instanceof Solid.Shape.Fillet) {
                fillets.add(solid);
            } else if (solid.shape() instanceof Solid.Shape.Plane
                    || solid.shape() instanceof Solid.Shape.TriggerPoint
                    || solid.shape() instanceof Solid.Shape.Text) {
                // 非材料/非几何特征：旧 placeAll 也不为其生成 Placed。
            } else {
                // Mirror / Pattern / Clone 以及未来类型先回退。
                return null;
            }
        }
        if (materials.isEmpty()) {
            return List.of();
        }
        final java.util.Set<UUID> materialIds = new java.util.HashSet<>();
        for (final Solid material : materials) {
            materialIds.add(material.id());
        }
        // 过渡阶段只支持归属到某个材料的圆角；指向切割/镜像/阵列等源实体的
        // EdgeRef 交给 legacy，避免静默丢边。
        for (final Solid fillet : fillets) {
            for (final Solid.Shape.EdgeRef ref
                    : ((Solid.Shape.Fillet) fillet.shape()).edges()) {
                if (!materialIds.contains(ref.solidId())) {
                    return null;
                }
            }
        }
        cuts.sort(Comparator.comparingInt(Solid::index));
        fillets.sort(Comparator.comparingInt(Solid::index));
        final List<Solid.Placed> out = new ArrayList<>();
        for (final Solid material : materials) {
            final Solid.Placed placed = evaluateMaterial(material, cuts, fillets, sketches);
            if (placed == null) {
                return null;
            }
            out.add(placed);
        }
        return out;
    }

    @Nullable
    private Solid.Placed evaluateMaterial(final Solid material, final List<Solid> cuts,
                                          final List<Solid> fillets,
                                          final Collection<Sketch> sketches) {
        final Sketch materialSketch = material.resolve(sketches);
        if (materialSketch == null) {
            return null;
        }
        final Frame3 frame = frameOf(materialSketch.plane());
        if (frame == null) {
            return null;
        }
        final Profile2D materialProfile = SketchProfiles.findExactProfile(materialSketch);
        if (materialProfile.isEmpty()) {
            return null;
        }
        final List<BodyHandle> owned = new ArrayList<>();
        try {
            BodyHandle handle = switch (material.shape()) {
                case final Solid.Shape.Extrusion extrusion -> {
                    final double[] range = extrusion.params().depthRange();
                    yield kernel.extrude(materialProfile, frame,
                            new ExtrudeSpec(range[0], range[1]));
                }
                case final Solid.Shape.Revolution revolution ->
                        kernel.revolve(materialProfile, frame, revolveSpec(revolution.params()));
                default -> null;
            };
            if (handle == null) {
                return null;
            }
            owned.add(handle);

            for (final Solid cut : cuts) {
                if (material.index() >= cut.index()) {
                    continue; // 切割只作用于树中位于它上方的材料
                }
                final Sketch cutSketch = cut.resolve(sketches);
                if (cutSketch == null) {
                    return null;
                }
                final Frame3 cutFrame = frameOf(cutSketch.plane());
                if (cutFrame == null) {
                    return null;
                }
                final Profile2D cutProfile = SketchProfiles.findExactProfile(cutSketch);
                if (cutProfile.isEmpty()) {
                    return null;
                }
                final BodyHandle tool = switch (cut.shape()) {
                    case final Solid.Shape.Cut c -> {
                        final double[] range = c.params().depthRange();
                        yield kernel.extrude(cutProfile, cutFrame,
                                new ExtrudeSpec(range[0], range[1]));
                    }
                    case final Solid.Shape.RevolutionCut rc ->
                            kernel.revolve(cutProfile, cutFrame, revolveSpec(rc.params()));
                    default -> null;
                };
                if (tool == null) {
                    return null;
                }
                owned.add(tool);
                final BodyHandle next = kernel.booleanOp(BooleanOp.DIFFERENCE, handle, List.of(tool));
                owned.add(next);
                handle = next;
            }

            for (final Solid fillet : fillets) {
                final Solid.Shape.Fillet f = (Solid.Shape.Fillet) fillet.shape();
                if (f.edges().isEmpty()) {
                    continue;
                }
                final List<EdgeSelector> selectors = new ArrayList<>(f.edges().size());
                for (final Solid.Shape.EdgeRef ref : f.edges()) {
                    if (!material.id().equals(ref.solidId())) {
                        continue; // 这条棱归属别的材料
                    }
                    final List<Vec3> polyline = new ArrayList<>();
                    for (final double[] p : ref.curvePoints()) {
                        polyline.add(new Vec3(p[0], p[1], p[2]));
                    }
                    selectors.add(new EdgeSelector(
                            new Vec3(ref.ax(), ref.ay(), ref.az()),
                            new Vec3(ref.bx(), ref.by(), ref.bz()),
                            polyline,
                            new Vec3(ref.n1x(), ref.n1y(), ref.n1z()),
                            new Vec3(ref.n2x(), ref.n2y(), ref.n2z()),
                            ref.isCurve() ? EdgeSelector.Role.TANGENT_CHAIN
                                    : EdgeSelector.Role.ONE_EDGE));
                }
                if (selectors.isEmpty()) {
                    continue;
                }
                final BodyHandle next = kernel.fillet(handle, selectors, f.radius());
                owned.add(next);
                handle = next;
            }

            final BakeResult baked = kernel.bake(handle,
                    new BakeSpec(TessellationSpec.render(), true, true, null));
            if (!baked.ok() || baked.mesh() == null || baked.topology() == null) {
                return null;
            }
            final SolidMesh.Mesh mesh = GeometryOutputAdapter.toMesh(baked.mesh());
            if (mesh.isEmpty()) {
                return null;
            }
            // S4: 让 Features.of/ofNow 直接消费后端精确拓扑，而不是从渲染网格重建。
            GeometryTopologyCache.register(mesh, GeometryOutputAdapter.toGraph(
                    material.id(), baked.topology(), baked.mesh()));
            final List<Vector3d[]> edges = edgesOf(baked.topology());
            final List<double[]> boxes = boxesOf(mesh);
            if (boxes.isEmpty()) {
                return null;
            }
            final Vector3d planeNormal = materialSketch.plane() == null
                    ? null : materialSketch.plane().normal();
            return new Solid.Placed(material, boxes, edges, mesh, planeNormal);
        } finally {
            for (final BodyHandle handle : owned) {
                try {
                    kernel.release(handle);
                } catch (final RuntimeException ignored) {
                    // Best-effort cleanup; a failed sidecar is already handled by fallback.
                }
            }
        }
    }

    @Nullable
    private static Frame3 frameOf(@Nullable final SketchPlane plane) {
        if (plane == null) {
            return null;
        }
        final Vector3d o = plane.origin();
        final Vector3d u = plane.axisU();
        final Vector3d v = plane.axisV();
        final Vector3d n = plane.normal();
        return new Frame3(new Vec3(o.x, o.y, o.z), new Vec3(u.x, u.y, u.z),
                new Vec3(v.x, v.y, v.z), new Vec3(n.x, n.y, n.z));
    }

    private static RevolveSpec revolveSpec(final Revolve.Params params) {
        return new RevolveSpec(new Vec2(params.axisU(), params.axisV()),
                new Vec2(params.dirU(), params.dirV()), params.signedRadians());
    }

    private static List<Vector3d[]> edgesOf(final TopologyInfo topology) {
        final List<Vector3d[]> out = new ArrayList<>();
        for (final TopologyInfo.EdgeInfo edge : topology.edges()) {
            final List<Vec3> line = edge.polyline();
            if (line.size() >= 2) {
                for (int i = 1; i < line.size(); i++) {
                    out.add(new Vector3d[] {vector(line.get(i - 1)), vector(line.get(i))});
                }
            } else if (edge.start() != null && edge.end() != null) {
                out.add(new Vector3d[] {vector(edge.start()), vector(edge.end())});
            }
        }
        return List.copyOf(out);
    }

    private static Vector3d vector(final Vec3 point) {
        return new Vector3d(point.x(), point.y(), point.z());
    }

    /**
     * 过渡碰撞代理：用 S3 bake 的网格在 Java 前端体素化，再把 OBB 转成 AABB 列表。
     * 真正的网格→代理策略由 S4 的碰撞适配器统一负责。
     */
    private static List<double[]> boxesOf(final SolidMesh.Mesh mesh) {
        final SolidCollision.VoxelResult voxels = SolidCollision.voxelBoxes(mesh,
                Solid.COLLISION_TARGET_CELL, Solid.COLLISION_MAX_BOXES,
                Solid.COLLISION_MIN_RES, Solid.COLLISION_MAX_RES);
        final List<double[]> out = new ArrayList<>(voxels.boxes().size());
        for (final SolidCollision.OrientedBox box : voxels.boxes()) {
            final Vector3d c = box.centre();
            final Vector3d h = box.halfExtents();
            double minX = Double.MAX_VALUE;
            double minY = Double.MAX_VALUE;
            double minZ = Double.MAX_VALUE;
            double maxX = -Double.MAX_VALUE;
            double maxY = -Double.MAX_VALUE;
            double maxZ = -Double.MAX_VALUE;
            for (int sx = -1; sx <= 1; sx += 2) {
                for (int sy = -1; sy <= 1; sy += 2) {
                    for (int sz = -1; sz <= 1; sz += 2) {
                        final Vector3d corner = new Vector3d(sx * h.x, sy * h.y, sz * h.z)
                                .rotate(box.rotation()).add(c);
                        minX = Math.min(minX, corner.x);
                        minY = Math.min(minY, corner.y);
                        minZ = Math.min(minZ, corner.z);
                        maxX = Math.max(maxX, corner.x);
                        maxY = Math.max(maxY, corner.y);
                        maxZ = Math.max(maxZ, corner.z);
                    }
                }
            }
            out.add(new double[] {minX, minY, minZ, maxX, maxY, maxZ});
        }
        return List.copyOf(out);
    }

    // ------------------------------------------------------------------
    // 旧应用层门面兼容方法：过渡期走 legacy；S4 再替换为精确拓扑/UV/预览
    // ------------------------------------------------------------------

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
        return GeometryRuntime.legacy().featureBounds(solid, bodySolids, sketches);
    }

    @Override
    @Nullable
    public List<double[][]> triangulateContours(final List<double[]> contours) {
        return GeometryRuntime.legacy().triangulateContours(contours);
    }

    @Override
    @Nullable
    public List<List<double[]>> unionContours(final List<double[]> contours) {
        return GeometryRuntime.legacy().unionContours(contours);
    }

    @Override
    @Nullable
    public SolidMesh.Mesh revolveContours(final List<double[]> contours, final int segments,
                                          final double degrees) {
        return GeometryRuntime.legacy().revolveContours(contours, segments, degrees);
    }

    @Override
    @Nullable
    public double[] filletEdgeInfo(final SolidMesh.Mesh mesh, final Vector3dc a, final Vector3dc b) {
        return GeometryRuntime.legacy().filletEdgeInfo(mesh, a, b);
    }

    @Override
    @Nullable
    public Vector3d[] filletFaceNormals(final SolidMesh.Mesh mesh, final Vector3dc a, final Vector3dc b) {
        return GeometryRuntime.legacy().filletFaceNormals(mesh, a, b);
    }

    @Override
    public int filletQuadrant(final Predicate<Vector3d> inside, final Vector3d a, final Vector3d b,
                              final Vector3d n1, final Vector3d n2, final double radius,
                              final double[] quadrantData) {
        return GeometryRuntime.legacy().filletQuadrant(inside, a, b, n1, n2, radius, quadrantData);
    }

    @Override
    public List<Vector3d[]> filletPreviewTriangles(final FilletPreviewSpec spec) {
        return GeometryRuntime.legacy().filletPreviewTriangles(spec);
    }

    @Override
    public void close() {
        kernel.close();
    }
}
