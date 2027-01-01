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
import com.ovo.sablestopnow.geometry.api.MeasureInfo;
import com.ovo.sablestopnow.geometry.api.ModelGeometryBackend;
import com.ovo.sablestopnow.geometry.api.Profile2D;
import com.ovo.sablestopnow.geometry.api.RevolveSpec;
import com.ovo.sablestopnow.geometry.api.TessellationSpec;
import com.ovo.sablestopnow.geometry.api.TopologyInfo;
import com.ovo.sablestopnow.geometry.api.TransformSpec;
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
import org.joml.Matrix3d;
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
     * Mirror/Pattern 只在其源为材料且 body 无 Fillet 时支持（复制拉伸+切割后的几何，
     * 与旧后端的 baseEvalOf 一致）；Clone 只支持单个材料源（复制未切割的原始材料几何）；
     * 圆角+镜像/阵列组合、指向非材料源的圆角等整体回退 legacy。
     */
    @Nullable
    private List<Solid.Placed> evaluateBody(final List<Solid> bodySolids,
                                            final Collection<Sketch> sketches) {
        final List<Solid> materials = new ArrayList<>();
        final List<Solid> cuts = new ArrayList<>();
        final List<Solid> fillets = new ArrayList<>();
        final List<Solid> mirrors = new ArrayList<>();
        final List<Solid> patterns = new ArrayList<>();
        final List<Solid> clones = new ArrayList<>();
        final Map<UUID, Solid> byId = new LinkedHashMap<>();
        for (final Solid solid : bodySolids) {
            byId.put(solid.id(), solid);
            if (solid.shape() instanceof Solid.Shape.Extrusion
                    || solid.shape() instanceof Solid.Shape.Revolution) {
                materials.add(solid);
            } else if (solid.shape() instanceof Solid.Shape.Cut
                    || solid.shape() instanceof Solid.Shape.RevolutionCut) {
                cuts.add(solid);
            } else if (solid.shape() instanceof Solid.Shape.Fillet) {
                fillets.add(solid);
            } else if (solid.shape() instanceof Solid.Shape.Mirror) {
                mirrors.add(solid);
            } else if (solid.shape() instanceof Solid.Shape.Pattern) {
                patterns.add(solid);
            } else if (solid.shape() instanceof Solid.Shape.Clone) {
                clones.add(solid);
            } else if (solid.shape() instanceof Solid.Shape.Plane
                    || solid.shape() instanceof Solid.Shape.TriggerPoint
                    || solid.shape() instanceof Solid.Shape.Text) {
                // 非材料/非几何特征：旧 placeAll 也不为其生成 Placed。
            } else {
                // 未来新增类型：先回退 legacy。
                return null;
            }
        }
        if (materials.isEmpty()) {
            return List.of();
        }
        cuts.sort(Comparator.comparingInt(Solid::index));
        fillets.sort(Comparator.comparingInt(Solid::index));
        // 圆角 EdgeRef 归属：材料 id 直接用；指向切割/基准面/圆角等非材料实体
        // （或失效 id）时，按旧后端语义用端点落在哪个材料的原始包围盒里重新归属。
        // 指向镜像/阵列/克隆的 EdgeRef 暂不支持，整体回退。
        final Map<UUID, List<FilletJob>> filletJobs = new LinkedHashMap<>();
        if (!remapFilletJobs(fillets, materials, byId, sketches, filletJobs)) {
            return null;
        }
        // 镜像/阵列的源验证：圆角源需要把圆角棱一起镜像/平移（暂不支持，回退 legacy）；
        // 材料、切割与非几何源可以忽略/参与（镜像体按旧后端 baseEvalOf 已扣全部切割）。
        if (!mirrors.isEmpty() || !patterns.isEmpty()) {
            for (final Solid mirror : mirrors) {
                if (!copySourcesSupported(mirror, byId)) {
                    return null;
                }
            }
            for (final Solid pattern : patterns) {
                if (!copySourcesSupported(pattern, byId)) {
                    return null;
                }
            }
        }
        for (final Solid clone : clones) {
            if (!cloneSourcesSupported(clone, byId)) {
                return null;
            }
        }
        final List<Solid.Placed> out = new ArrayList<>();
        for (final Solid material : materials) {
            final Solid.Placed placed = evaluateMaterial(material, cuts,
                    filletJobs.getOrDefault(material.id(), List.of()), sketches);
            if (placed == null) {
                return null;
            }
            out.add(placed);
        }
        // 镜像：源使用"拉伸+切割之后、圆角之前"的几何；每个源单独输出。
        for (final Solid mirror : mirrors) {
            final Solid.Shape.Mirror m = (Solid.Shape.Mirror) mirror.shape();
            double[] point = {m.ox(), m.oy(), m.oz()};
            double[] normal = {m.nx(), m.ny(), m.nz()};
            if (m.followsPlane()) {
                final Solid planeSolid = byId.get(m.planeSolidId());
                if (planeSolid != null
                        && planeSolid.shape() instanceof final Solid.Shape.Plane plane) {
                    point = plane.offsetOrigin();
                    normal = new double[] {plane.nx(), plane.ny(), plane.nz()};
                }
            }
            final TransformSpec spec = new TransformSpec.Mirror(
                    new Vec3(point[0], point[1], point[2]),
                    new Vec3(normal[0], normal[1], normal[2]));
            for (final UUID sourceId : m.sources()) {
                final Solid source = byId.get(sourceId);
                if (source == null) {
                    return null;
                }
                if (!(source.shape() instanceof Solid.Shape.Extrusion
                        || source.shape() instanceof Solid.Shape.Revolution)) {
                    continue; // 非几何源已在 copySourcesSupported 中验证
                }
                final List<Solid.Placed> copies = evaluateCopies(source, cuts, sketches, mirror,
                        List.of(spec));
                if (copies == null) {
                    return null;
                }
                out.addAll(copies);
            }
        }
        // 阵列：每个非零偏移输出一份；偏移是方向的笛卡尔积。
        for (final Solid pattern : patterns) {
            final Solid.Shape.Pattern pt = (Solid.Shape.Pattern) pattern.shape();
            final List<TransformSpec> transforms = new ArrayList<>();
            for (final Vec3 offset : patternOffsets(pt.dirs())) {
                transforms.add(new TransformSpec.Translate(offset));
            }
            if (transforms.isEmpty()) {
                continue;
            }
            for (final UUID sourceId : pt.sources()) {
                final Solid source = byId.get(sourceId);
                if (source == null) {
                    return null;
                }
                if (!(source.shape() instanceof Solid.Shape.Extrusion
                        || source.shape() instanceof Solid.Shape.Revolution)) {
                    continue;
                }
                final List<Solid.Placed> copies = evaluateCopies(source, cuts, sketches, pattern,
                        transforms);
                if (copies == null) {
                    return null;
                }
                out.addAll(copies);
            }
        }
        // 克隆：只支持单个材料源；复制未切割/未圆角的原始材料几何，
        // 变换顺序与 legacy clonePoint 一致：缩放 -> 绕公共中心 Z/Y/X 旋转 -> 平移。
        for (final Solid clone : clones) {
            final Solid.Shape.Clone cl = (Solid.Shape.Clone) clone.shape();
            Solid source = null;
            for (final UUID sourceId : cl.sources()) {
                final Solid candidate = byId.get(sourceId);
                if (candidate == null) {
                    return null;
                }
                if (candidate.shape() instanceof Solid.Shape.Extrusion
                        || candidate.shape() instanceof Solid.Shape.Revolution) {
                    source = candidate;
                    break; // cloneSourcesSupported 已保证最多一个材料源
                }
            }
            if (source == null) {
                continue; // 全是非几何源，与 legacy 一样不产出
            }
            final Solid.Placed copy = evaluateClone(source, sketches, clone, cl);
            if (copy == null) {
                return null;
            }
            out.add(copy);
        }
        return out;
    }

    private static boolean cloneSourcesSupported(final Solid feature,
                                                 final Map<UUID, Solid> byId) {
        final Solid.Shape.Clone clone = (Solid.Shape.Clone) feature.shape();
        int materialSources = 0;
        for (final UUID sourceId : clone.sources()) {
            final Solid source = byId.get(sourceId);
            if (source == null) {
                return false;
            }
            if (source.shape() instanceof Solid.Shape.Extrusion
                    || source.shape() instanceof Solid.Shape.Revolution) {
                materialSources++;
            } else if (source.shape() instanceof Solid.Shape.Plane
                    || source.shape() instanceof Solid.Shape.TriggerPoint
                    || source.shape() instanceof Solid.Shape.Text) {
                // 非几何源忽略
            } else {
                // 切割/圆角/镜像/阵列/克隆源需要 evaluateSelected 语义，暂不支持
                return false;
            }
        }
        return materialSources <= 1;
    }

    private static boolean copySourcesSupported(final Solid feature,
                                                final Map<UUID, Solid> byId) {
        final List<UUID> sources = feature.shape() instanceof final Solid.Shape.Mirror mirror
                ? mirror.sources()
                : feature.shape() instanceof final Solid.Shape.Pattern pattern
                        ? pattern.sources() : List.of();
        for (final UUID sourceId : sources) {
            final Solid source = byId.get(sourceId);
            if (source == null) {
                return false;
            }
            if (source.shape() instanceof Solid.Shape.Extrusion
                    || source.shape() instanceof Solid.Shape.Revolution
                    || source.shape() instanceof Solid.Shape.Cut
                    || source.shape() instanceof Solid.Shape.RevolutionCut
                    || source.shape() instanceof Solid.Shape.Mirror
                    || source.shape() instanceof Solid.Shape.Pattern
                    || source.shape() instanceof Solid.Shape.Clone
                    || source.shape() instanceof Solid.Shape.Plane
                    || source.shape() instanceof Solid.Shape.TriggerPoint
                    || source.shape() instanceof Solid.Shape.Text) {
                continue;
            }
            // Fillet 源会把圆角棱一起镜像/平移，过渡后端暂不支持。
            return false;
        }
        return true;
    }

    private static List<Vec3> patternOffsets(final List<Solid.Shape.Dir> dirs) {
        final List<double[]> offsets = new ArrayList<>();
        offsets.add(new double[] {0, 0, 0});
        for (final Solid.Shape.Dir dir : dirs) {
            final List<double[]> next = new ArrayList<>();
            for (final double[] base : offsets) {
                for (int i = 0; i < dir.count(); i++) {
                    final double t = dir.spacing() * i;
                    next.add(new double[] {base[0] + dir.dx() * t, base[1] + dir.dy() * t,
                            base[2] + dir.dz() * t});
                }
            }
            offsets.clear();
            offsets.addAll(next);
        }
        final List<Vec3> out = new ArrayList<>();
        for (final double[] offset : offsets) {
            if (Math.abs(offset[0]) + Math.abs(offset[1]) + Math.abs(offset[2]) < 1.0e-9) {
                continue; // 原位置由材料自己输出
            }
            out.add(new Vec3(offset[0], offset[1], offset[2]));
        }
        return out;
    }

    /**
     * 镜像/阵列副本：按旧后端 {@code baseEvalOf} 的口径使用 body 的**全部切割**，
     * 再逐副本变换、bake、适配为 Placed。
     */
    @Nullable
    private List<Solid.Placed> evaluateCopies(final Solid material, final List<Solid> cuts,
                                              final Collection<Sketch> sketches,
                                              final Solid feature,
                                              final List<TransformSpec> transforms) {
        final List<BodyHandle> owned = new ArrayList<>();
        try {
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
            BodyHandle base = createHandle(material, materialProfile, frame);
            if (base == null) {
                return null;
            }
            owned.add(base);
            for (final Solid cut : cuts) {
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
                final BodyHandle tool = createHandle(cut, cutProfile, cutFrame);
                if (tool == null) {
                    return null;
                }
                owned.add(tool);
                final BodyHandle next = kernel.booleanOp(BooleanOp.DIFFERENCE, base,
                        List.of(tool));
                owned.add(next);
                base = next;
            }
            final Vector3d planeNormal = materialSketch.plane() == null
                    ? null : materialSketch.plane().normal();
            final List<Solid.Placed> out = new ArrayList<>();
            for (final TransformSpec transform : transforms) {
                final BodyHandle copy = kernel.transform(base, transform);
                owned.add(copy);
                final Solid view = new Solid(feature.id(), feature.body(), material.sketchId(),
                        feature.index(), material.shape(), material.appearance());
                final Solid.Placed placed = bakePlaced(view, copy, planeNormal);
                if (placed == null) {
                    return null;
                }
                out.add(placed);
            }
            return out;
        } finally {
            for (final BodyHandle handle : owned) {
                try {
                    kernel.release(handle);
                } catch (final RuntimeException ignored) {
                    // Best-effort cleanup; fallback handles sidecar failures.
                }
            }
        }
    }

    /**
     * 克隆单个材料源：复制未切割/未圆角的原始几何，绕其包围盒中心缩放、旋转、平移。
     * JOML {@code rotationXYZ} = Rx·Ry·Rz，因此几何按 Z→Y→X 顺序依次旋转才等价。
     */
    @Nullable
    private Solid.Placed evaluateClone(final Solid material, final Collection<Sketch> sketches,
                                       final Solid cloneSolid, final Solid.Shape.Clone cl) {
        final List<BodyHandle> owned = new ArrayList<>();
        try {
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
            BodyHandle handle = createHandle(material, materialProfile, frame);
            if (handle == null) {
                return null;
            }
            owned.add(handle);
            final MeasureInfo measure = kernel.measure(handle);
            if (measure.bbox() == null) {
                return null;
            }
            final Vec3 min = measure.bbox().min();
            final Vec3 max = measure.bbox().max();
            final Vec3 center = new Vec3((min.x() + max.x()) * 0.5,
                    (min.y() + max.y()) * 0.5, (min.z() + max.z()) * 0.5);

            handle = applyTransform(handle,
                    new TransformSpec.Scale(center, cl.scale()), owned);
            if (cl.rz() != 0.0) {
                handle = applyTransform(handle, new TransformSpec.Rotate(center,
                        new Vec3(0, 0, 1), Math.toRadians(cl.rz())), owned);
            }
            if (cl.ry() != 0.0) {
                handle = applyTransform(handle, new TransformSpec.Rotate(center,
                        new Vec3(0, 1, 0), Math.toRadians(cl.ry())), owned);
            }
            if (cl.rx() != 0.0) {
                handle = applyTransform(handle, new TransformSpec.Rotate(center,
                        new Vec3(1, 0, 0), Math.toRadians(cl.rx())), owned);
            }
            if (cl.tx() != 0.0 || cl.ty() != 0.0 || cl.tz() != 0.0) {
                handle = applyTransform(handle, new TransformSpec.Translate(
                        new Vec3(cl.tx(), cl.ty(), cl.tz())), owned);
            }

            Vector3d planeNormal = materialSketch.plane() == null
                    ? null : materialSketch.plane().normal();
            if (planeNormal != null) {
                final Matrix3d rotation = Solid.cloneRotation(cl.rx(), cl.ry(), cl.rz());
                planeNormal = rotation.transform(new Vector3d(planeNormal)).normalize();
            }
            final Solid view = new Solid(cloneSolid.id(), cloneSolid.body(), material.sketchId(),
                    cloneSolid.index(), material.shape(), material.appearance());
            return bakePlaced(view, handle, planeNormal);
        } finally {
            for (final BodyHandle handle : owned) {
                try {
                    kernel.release(handle);
                } catch (final RuntimeException ignored) {
                    // Best-effort cleanup; fallback handles sidecar failures.
                }
            }
        }
    }

    private BodyHandle applyTransform(final BodyHandle handle, final TransformSpec spec,
                                      final List<BodyHandle> owned) {
        final BodyHandle next = kernel.transform(handle, spec);
        owned.add(next);
        return next;
    }

    @Nullable
    private BodyHandle createHandle(final Solid feature, final Profile2D profile,
                                    final Frame3 frame) {
        if (feature.shape() instanceof final Solid.Shape.Extrusion extrusion) {
            final double[] range = extrusion.params().depthRange();
            return kernel.extrude(profile, frame, new ExtrudeSpec(range[0], range[1]));
        }
        if (feature.shape() instanceof final Solid.Shape.Revolution revolution) {
            return kernel.revolve(profile, frame, revolveSpec(revolution.params()));
        }
        if (feature.shape() instanceof final Solid.Shape.Cut cut) {
            final double[] range = cut.params().depthRange();
            return kernel.extrude(profile, frame, new ExtrudeSpec(range[0], range[1]));
        }
        if (feature.shape() instanceof final Solid.Shape.RevolutionCut cut) {
            return kernel.revolve(profile, frame, revolveSpec(cut.params()));
        }
        return null;
    }

    @Nullable
    private Solid.Placed bakePlaced(final Solid view, final BodyHandle handle,
                                    @Nullable final Vector3d planeNormal) {
        final BakeResult baked = kernel.bake(handle,
                new BakeSpec(TessellationSpec.render(), true, true, null));
        if (!baked.ok() || baked.mesh() == null || baked.topology() == null) {
            return null;
        }
        final SolidMesh.Mesh mesh = GeometryOutputAdapter.toMesh(baked.mesh());
        if (mesh.isEmpty()) {
            return null;
        }
        GeometryTopologyCache.register(mesh, GeometryOutputAdapter.toGraph(
                view.id(), baked.topology(), baked.mesh()));
        final List<Vector3d[]> edges = edgesOf(baked.topology());
        final List<double[]> boxes = boxesOf(mesh);
        if (boxes.isEmpty()) {
            return null;
        }
        return new Solid.Placed(view, boxes, edges, mesh, planeNormal);
    }

    private record FilletJob(double radius, List<Solid.Shape.EdgeRef> edges) {
    }

    private boolean remapFilletJobs(final List<Solid> fillets, final List<Solid> materials,
                                    final Map<UUID, Solid> byId,
                                    final Collection<Sketch> sketches,
                                    final Map<UUID, List<FilletJob>> jobs) {
        final Map<UUID, double[]> bounds = new LinkedHashMap<>();
        for (final Solid fillet : fillets) {
            final Solid.Shape.Fillet f = (Solid.Shape.Fillet) fillet.shape();
            if (f.edges().isEmpty()) {
                continue;
            }
            final Map<UUID, List<Solid.Shape.EdgeRef>> byMaterial = new LinkedHashMap<>();
            for (final Solid.Shape.EdgeRef ref : f.edges()) {
                final Solid src = byId.get(ref.solidId());
                if (src != null && (src.shape() instanceof Solid.Shape.Mirror
                        || src.shape() instanceof Solid.Shape.Pattern
                        || src.shape() instanceof Solid.Shape.Clone)) {
                    return false; // 镜像/阵列/克隆产物上的圆角需复制棱，暂不支持
                }
                Solid target = null;
                if (src != null && (src.shape() instanceof Solid.Shape.Extrusion
                        || src.shape() instanceof Solid.Shape.Revolution)) {
                    target = src;
                } else {
                    // 指向切割/基准面/圆角或失效 id：按旧后端语义用棱起点所在材料包围盒
                    target = materialAtEndpoint(ref, materials, sketches, bounds);
                }
                if (target != null) {
                    byMaterial.computeIfAbsent(target.id(), ignored -> new ArrayList<>()).add(ref);
                }
                // target == null：旧后端同样会跳过这条无法归属的棱
            }
            for (final Map.Entry<UUID, List<Solid.Shape.EdgeRef>> entry : byMaterial.entrySet()) {
                jobs.computeIfAbsent(entry.getKey(), ignored -> new ArrayList<>())
                        .add(new FilletJob(f.radius(), List.copyOf(entry.getValue())));
            }
        }
        return true;
    }

    @Nullable
    private Solid materialAtEndpoint(final Solid.Shape.EdgeRef ref, final List<Solid> materials,
                                     final Collection<Sketch> sketches,
                                     final Map<UUID, double[]> bounds) {
        for (final Solid material : materials) {
            if (!bounds.containsKey(material.id())) {
                bounds.put(material.id(), rawMaterialBounds(material, sketches));
            }
            final double[] b = bounds.get(material.id());
            if (b == null) {
                continue;
            }
            // 与旧后端 FilletCutter 归属回退相同的 0.05 容差与首点判断
            if (ref.ax() > b[0] - 0.05 && ref.ax() < b[3] + 0.05
                    && ref.ay() > b[1] - 0.05 && ref.ay() < b[4] + 0.05
                    && ref.az() > b[2] - 0.05 && ref.az() < b[5] + 0.05) {
                return material;
            }
        }
        return null;
    }

    @Nullable
    private double[] rawMaterialBounds(final Solid material, final Collection<Sketch> sketches) {
        final Sketch sketch = material.resolve(sketches);
        if (sketch == null) {
            return null;
        }
        final Frame3 frame = frameOf(sketch.plane());
        if (frame == null) {
            return null;
        }
        final Profile2D profile = SketchProfiles.findExactProfile(sketch);
        if (profile.isEmpty()) {
            return null;
        }
        final BodyHandle handle = createHandle(material, profile, frame);
        if (handle == null) {
            return null;
        }
        try {
            final MeasureInfo measure = kernel.measure(handle);
            if (measure.bbox() == null) {
                return null;
            }
            final Vec3 min = measure.bbox().min();
            final Vec3 max = measure.bbox().max();
            return new double[] {min.x(), min.y(), min.z(), max.x(), max.y(), max.z()};
        } finally {
            try {
                kernel.release(handle);
            } catch (final RuntimeException ignored) {
                // Best-effort cleanup.
            }
        }
    }

    @Nullable
    private Solid.Placed evaluateMaterial(final Solid material, final List<Solid> cuts,
                                          final List<FilletJob> fillets,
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

            for (final FilletJob job : fillets) {
                if (job.edges().isEmpty()) {
                    continue;
                }
                final List<EdgeSelector> selectors = new ArrayList<>(job.edges().size());
                for (final Solid.Shape.EdgeRef ref : job.edges()) {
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
                final BodyHandle next = kernel.fillet(handle, selectors, job.radius());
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
