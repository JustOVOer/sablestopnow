package com.ovo.sablestopnow.geometry.smlib;

import com.ovo.sablestopnow.geometry.GeometryRuntime;
import com.ovo.sablestopnow.geometry.api.Arc2;
import com.ovo.sablestopnow.geometry.api.BackendInfo;
import com.ovo.sablestopnow.geometry.api.BakeResult;
import com.ovo.sablestopnow.geometry.api.BakeSpec;
import com.ovo.sablestopnow.geometry.api.Bezier2;
import com.ovo.sablestopnow.geometry.api.BodyHandle;
import com.ovo.sablestopnow.geometry.api.BooleanOp;
import com.ovo.sablestopnow.geometry.api.Circle2;
import com.ovo.sablestopnow.geometry.api.Curve2D;
import com.ovo.sablestopnow.geometry.api.EdgeSelector;
import com.ovo.sablestopnow.geometry.api.ExtrudeSpec;
import com.ovo.sablestopnow.geometry.api.FilletPreviewSpec;
import com.ovo.sablestopnow.geometry.api.Frame3;
import com.ovo.sablestopnow.geometry.api.GeometryError;
import com.ovo.sablestopnow.geometry.api.GeometryKernel;
import com.ovo.sablestopnow.geometry.api.GeometryKernelException;
import com.ovo.sablestopnow.geometry.api.Line2;
import com.ovo.sablestopnow.geometry.api.MeasureInfo;
import com.ovo.sablestopnow.geometry.api.ModelGeometryBackend;
import com.ovo.sablestopnow.geometry.api.Profile2D;
import com.ovo.sablestopnow.geometry.api.Region2D;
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
import com.ovo.sablestopnow.sketch.Features;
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
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.function.Supplier;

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

    private volatile GeometryKernel kernel;
    /** null = 外部注入的内核（测试/嵌入），不可自动重启。 */
    @Nullable
    private final Supplier<GeometryKernel> factory;
    private final Object restartLock = new Object();
    private volatile boolean restartNeeded;
    private static final AtomicLong FALLBACK_LOGS = new AtomicLong();
    private static final int MAX_FALLBACK_LOGS = 20;

    public SmlibGeometryBackend(final GeometryKernel kernel) {
        this.kernel = kernel;
        this.factory = null;
    }

    private SmlibGeometryBackend(final GeometryKernel kernel,
                                 final Supplier<GeometryKernel> factory) {
        this.kernel = kernel;
        this.factory = factory;
    }

    /** 启动外部/内嵌 sidecar 并返回过渡后端（调用方负责 close）。 */
    public static SmlibGeometryBackend open() {
        return new SmlibGeometryBackend(SmlibKernel.open(), SmlibKernel::open);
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
        if (!ensureKernelAvailable()) {
            logFallback("sidecar restart failed");
            return GeometryRuntime.legacy().placeAll(solids, sketches);
        }
        try {
            final List<Solid.Placed> result = evaluateWithKernel(solids, sketches);
            if (result != null) {
                return result;
            }
            logFallback("unsupported feature/body/profile");
        } catch (final GeometryKernelException error) {
            // 整个调用回退 legacy；崩溃/超时/句柄失效时下次调用前重启 sidecar。
            final GeometryError.Code code = error.error().code();
            logFallback(code + ": " + error.getMessage());
            if (code == GeometryError.Code.KERNEL_CRASH
                    || code == GeometryError.Code.KERNEL_TIMEOUT
                    || code == GeometryError.Code.UNKNOWN_HANDLE) {
                restartNeeded = true;
            }
        }
        return GeometryRuntime.legacy().placeAll(solids, sketches);
    }

    private static void logFallback(final String reason) {
        final long count = FALLBACK_LOGS.incrementAndGet();
        if (count <= MAX_FALLBACK_LOGS) {
            System.err.println("[sablestopnow][smlib] fallback legacy: " + reason);
        } else if (count == MAX_FALLBACK_LOGS + 1) {
            System.err.println("[sablestopnow][smlib] additional fallback logs suppressed");
        }
    }

    private boolean ensureKernelAvailable() {
        if (factory == null) {
            return true;
        }
        final GeometryKernel current = kernel;
        if (!restartNeeded && kernelAlive(current)) {
            return true;
        }
        synchronized (restartLock) {
            final GeometryKernel now = kernel;
            if (!restartNeeded && kernelAlive(now)) {
                return true;
            }
            try {
                now.close();
            } catch (final RuntimeException ignored) {
                // Best-effort cleanup of the dead/old sidecar.
            }
            try {
                kernel = factory.get();
                restartNeeded = false;
                return true;
            } catch (final RuntimeException error) {
                restartNeeded = true;
                return false;
            }
        }
    }

    private static boolean kernelAlive(final GeometryKernel kernel) {
        return !(kernel instanceof SmlibKernel smlib) || smlib.alive();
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
        final Map<UUID, List<FilletJob>> featureFilletJobs = new LinkedHashMap<>();
        if (!remapFilletJobs(fillets, materials, byId, sketches, filletJobs,
                featureFilletJobs)) {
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
            final Optional<Solid.Placed> placed = evaluateMaterial(material, cuts,
                    filletJobs.getOrDefault(material.id(), List.of()), sketches);
            if (placed == null) {
                return null;
            }
            placed.ifPresent(out::add);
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
            final List<CopyStep> steps = List.of(new CopyStep(spec, null));
            for (final UUID sourceId : m.sources()) {
                final Solid source = byId.get(sourceId);
                if (source == null) {
                    return null;
                }
                if (!(source.shape() instanceof Solid.Shape.Extrusion
                        || source.shape() instanceof Solid.Shape.Revolution)) {
                    continue; // 非几何源已在 copySourcesSupported 中验证
                }
                final List<FilletJob> copyJobs = new ArrayList<>(
                        featureFilletJobs.getOrDefault(mirror.id(), List.of()));
                copyJobs.addAll(sourceFilletJobs(m.sources(), source, byId,
                        new Vec3(point[0], point[1], point[2]),
                        new Vec3(normal[0], normal[1], normal[2])));
                final List<Solid.Placed> copies = evaluateCopies(source, cuts, sketches, mirror,
                        steps, copyJobs);
                if (copies == null) {
                    return null;
                }
                out.addAll(copies);
            }
        }
        // 阵列：每个非零偏移输出一份；偏移是方向的笛卡尔积。
        for (final Solid pattern : patterns) {
            final Solid.Shape.Pattern pt = (Solid.Shape.Pattern) pattern.shape();
            final List<CopyStep> steps = new ArrayList<>();
            for (final Vec3 offset : patternOffsets(pt.dirs())) {
                steps.add(new CopyStep(new TransformSpec.Translate(offset), offset));
            }
            if (steps.isEmpty()) {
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
                final List<FilletJob> copyJobs = new ArrayList<>(
                        featureFilletJobs.getOrDefault(pattern.id(), List.of()));
                copyJobs.addAll(sourceFilletJobs(pt.sources(), source, byId, null, null));
                final List<Solid.Placed> copies = evaluateCopies(source, cuts, sketches, pattern,
                        steps, copyJobs);
                if (copies == null) {
                    return null;
                }
                out.addAll(copies);
            }
        }
        // 克隆：按 evaluateSelected 语义只复制选中的特征（材料/Cut/圆角），
        // 公共中心取选中几何网格包围盒的并集中心；输出网格/线框/盒做与旧后端相同的
        // clonePoint/cloneMesh 变换，特征图复用源精确图做 Features.transform。
        for (final Solid clone : clones) {
            final Solid.Shape.Clone cl = (Solid.Shape.Clone) clone.shape();
            final List<Solid> selected = new ArrayList<>();
            for (final Solid candidate : bodySolids) {
                if (!cl.sources().contains(candidate.id())) {
                    continue;
                }
                if (candidate.shape() instanceof Solid.Shape.Extrusion
                        || candidate.shape() instanceof Solid.Shape.Revolution
                        || candidate.shape() instanceof Solid.Shape.Cut
                        || candidate.shape() instanceof Solid.Shape.RevolutionCut
                        || candidate.shape() instanceof Solid.Shape.Fillet) {
                    selected.add(candidate);
                }
            }
            if (selected.isEmpty()) {
                continue; // 全是非几何/镜像/阵列/克隆源：与 evaluateSelected 一样不产出
            }
            final List<Solid.Placed> selectedPlaced = evaluateBody(selected, sketches);
            if (selectedPlaced == null) {
                return null;
            }
            if (selectedPlaced.isEmpty()) {
                continue;
            }
            double minX = Double.MAX_VALUE;
            double minY = Double.MAX_VALUE;
            double minZ = Double.MAX_VALUE;
            double maxX = -Double.MAX_VALUE;
            double maxY = -Double.MAX_VALUE;
            double maxZ = -Double.MAX_VALUE;
            boolean any = false;
            for (final Solid.Placed source : selectedPlaced) {
                if (source.mesh() == null || source.mesh().isEmpty()) {
                    continue;
                }
                for (final SolidMesh.Vertex v : source.mesh().vertices()) {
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
                continue;
            }
            final Vector3d center = new Vector3d((minX + maxX) * 0.5,
                    (minY + maxY) * 0.5, (minZ + maxZ) * 0.5);
            final Matrix3d rot = Solid.cloneRotation(cl.rx(), cl.ry(), cl.rz());
            for (final Solid.Placed source : selectedPlaced) {
                final Solid src = source.solid();
                final List<double[]> boxes = new ArrayList<>(source.boxes().size());
                for (final double[] b : source.boxes()) {
                    boxes.add(Solid.cloneBox(b, center, rot, cl.scale(),
                            cl.tx(), cl.ty(), cl.tz()));
                }
                final List<Vector3d[]> edges = Solid.cloneEdges(source.edges(), center, rot,
                        cl.scale(), cl.tx(), cl.ty(), cl.tz());
                final SolidMesh.Mesh mesh = Solid.cloneMesh(source.mesh(), center, rot,
                        cl.scale(), cl.tx(), cl.ty(), cl.tz());
                if (edges.isEmpty() && (mesh == null || mesh.isEmpty())) {
                    continue;
                }
                final Solid view = new Solid(clone.id(), clone.body(), src.sketchId(),
                        clone.index(), src.shape(), src.appearance());
                final Vector3d viewNormal = source.planeNormal() == null ? null
                        : Solid.cloneDirection(source.planeNormal(), rot).normalize();
                final Solid.Placed placed = new Solid.Placed(view, boxes, edges, mesh,
                        viewNormal);
                final Features.Graph sourceGraph = Features.ofNow(source);
                if (sourceGraph != null && mesh != null && !mesh.isEmpty()) {
                    final Features.Graph transformed = Features.transform(sourceGraph, view.id(),
                            p -> Solid.clonePoint(p, center, rot, cl.scale(),
                                    cl.tx(), cl.ty(), cl.tz()),
                            d -> Solid.cloneDirection(d, rot), cl.scale());
                    GeometryTopologyCache.register(mesh, transformed);
                }
                out.add(placed);
            }
        }
        return out;
    }

    private static boolean cloneSourcesSupported(final Solid feature,
                                                 final Map<UUID, Solid> byId) {
        final Solid.Shape.Clone clone = (Solid.Shape.Clone) feature.shape();
        for (final UUID sourceId : clone.sources()) {
            final Solid source = byId.get(sourceId);
            if (source == null) {
                return false;
            }
            if (source.shape() instanceof Solid.Shape.Extrusion
                    || source.shape() instanceof Solid.Shape.Revolution
                    || source.shape() instanceof Solid.Shape.Cut
                    || source.shape() instanceof Solid.Shape.RevolutionCut
                    || source.shape() instanceof Solid.Shape.Fillet
                    || source.shape() instanceof Solid.Shape.Plane
                    || source.shape() instanceof Solid.Shape.TriggerPoint
                    || source.shape() instanceof Solid.Shape.Text
                    || source.shape() instanceof Solid.Shape.Mirror
                    || source.shape() instanceof Solid.Shape.Pattern
                    || source.shape() instanceof Solid.Shape.Clone) {
                continue;
            }
            return false;
        }
        return true;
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
                    || source.shape() instanceof Solid.Shape.Fillet
                    || source.shape() instanceof Solid.Shape.Mirror
                    || source.shape() instanceof Solid.Shape.Pattern
                    || source.shape() instanceof Solid.Shape.Clone
                    || source.shape() instanceof Solid.Shape.Plane
                    || source.shape() instanceof Solid.Shape.TriggerPoint
                    || source.shape() instanceof Solid.Shape.Text) {
                continue;
            }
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
                                              final List<CopyStep> steps,
                                              final List<FilletJob> featureFillets) {
        final List<BodyHandle> owned = new ArrayList<>();
        try {
            final Sketch materialSketch = material.resolve(sketches);
            if (materialSketch == null) {
                return List.of();
            }
            final Frame3 frame = frameOf(materialSketch.plane());
            if (frame == null) {
                return List.of();
            }
            final Profile2D materialProfile = SketchProfiles.findExactProfile(materialSketch);
            if (materialProfile.isEmpty()) {
                return List.of();
            }
            BodyHandle base = createHandle(material, materialProfile, frame);
            if (base == null) {
                return null;
            }
            owned.add(base);
            for (final Solid cut : cuts) {
                if (material.index() >= cut.index()) {
                    // A copy of a material must not be cut by a cut feature
                    // below that material in the tree.  The old backend's
                    // optimistic box subtraction sometimes left the copy
                    // behind anyway; an exact B-rep boolean would delete it.
                    // Applying the same index scope as the main material keeps
                    // the copy and the source semantically identical.
                    continue;
                }
                if (cutFullyCoversMaterial(material, cut)) {
                    return List.of();
                }
                final Sketch cutSketch = cut.resolve(sketches);
                if (cutSketch == null) {
                    continue; // 旧后端对缺草图的切割也是跳过
                }
                final Frame3 cutFrame = frameOf(cutSketch.plane());
                if (cutFrame == null) {
                    continue;
                }
                final Profile2D cutProfile = SketchProfiles.findExactProfile(cutSketch);
                if (cutProfile.isEmpty()) {
                    continue;
                }
                final BodyHandle tool = createCutTool(cut, cutProfile, cutFrame, base);
                if (tool == null) {
                    return null;
                }
                owned.add(tool);
                try {
                    final BodyHandle next = booleanCut(cut, cutProfile, cutFrame, base, tool,
                            owned);
                    owned.add(next);
                    base = next;
                } catch (final GeometryKernelException error) {
                    if (error.error().code() == GeometryError.Code.EMPTY_RESULT) {
                        return List.of();
                    }
                    throw error;
                }
            }
            final Vector3d planeNormal = materialSketch.plane() == null
                    ? null : materialSketch.plane().normal();
            final Vector3d planeOrigin = materialSketch.plane() == null
                    ? null : materialSketch.plane().origin();
            final List<Solid.Placed> out = new ArrayList<>();
            for (final CopyStep step : steps) {
                BodyHandle copy = kernel.transform(base, step.transform());
                owned.add(copy);
                for (final FilletJob job : featureFillets) {
                    if (job.edges().isEmpty()) {
                        continue;
                    }
                    final List<EdgeSelector> selectors = new ArrayList<>(job.edges().size());
                    for (final Solid.Shape.EdgeRef ref : job.edges()) {
                        // 阵列副本的 EdgeRef 与旧后端一样按本副本偏移平移；
                        // 镜像副本保持点击时已反射的坐标。
                        final Solid.Shape.EdgeRef effective = step.offset() == null
                                ? ref : translateRef(ref, step.offset());
                        selectors.add(selectorOf(effective));
                    }
                    final BodyHandle next = kernel.fillet(copy, selectors, job.radius());
                    owned.add(next);
                    copy = next;
                }
                final Solid view = new Solid(feature.id(), feature.body(), material.sketchId(),
                        feature.index(), material.shape(), material.appearance());
                final Solid.Placed placed = bakePlaced(view, copy, planeOrigin, planeNormal);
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
     * 创建切割工具。轴对齐/共面的刀口会让精确 B-rep 布尔看到“刀面与体面重合”；
     * 当刀的某一端正好落在当前目标的投影边界上时，把该端多伸出去 0.02，
     * 让它像真实刀具一样穿过表面，而不是与表面齐平。
     *
     * <p>只在端面与目标边界重合（1e-4 内）时外伸；盲切/仍停在目标内部的端面
     * 保持原深度，不会把盲孔切穿。
     */
    private BodyHandle createCutTool(final Solid cut, final Profile2D profile,
                                     final Frame3 frame, final BodyHandle target) {
        if (cut.shape() instanceof final Solid.Shape.Cut extruded) {
            final double[] range = extendCutRange(extruded.params().depthRange(), frame, target);
            return kernel.extrude(profile, frame, new ExtrudeSpec(range[0], range[1]));
        }
        if (cut.shape() instanceof final Solid.Shape.RevolutionCut revolved) {
            return kernel.revolve(profile, frame, revolveSpec(revolved.params()));
        }
        return null;
    }

    private double[] extendCutRange(final double[] range, final Frame3 frame,
                                    final BodyHandle target) {
        try {
            final MeasureInfo measure = kernel.measure(target);
            if (measure == null || measure.bbox() == null) {
                return range;
            }
            final Vec3 min = measure.bbox().min();
            final Vec3 max = measure.bbox().max();
            final Vec3 n = frame.n();
            final double length = Math.sqrt(n.x() * n.x() + n.y() * n.y() + n.z() * n.z());
            if (!(length > 1.0e-12)) {
                return range;
            }
            final double nx = n.x() / length;
            final double ny = n.y() / length;
            final double nz = n.z() / length;
            final Vec3 origin = frame.origin();
            double tmin = Double.MAX_VALUE;
            double tmax = -Double.MAX_VALUE;
            for (int i = 0; i < 8; i++) {
                final double x = (i & 1) == 0 ? min.x() : max.x();
                final double y = (i & 2) == 0 ? min.y() : max.y();
                final double z = (i & 4) == 0 ? min.z() : max.z();
                final double t = (x - origin.x()) * nx + (y - origin.y()) * ny
                        + (z - origin.z()) * nz;
                tmin = Math.min(tmin, t);
                tmax = Math.max(tmax, t);
            }
            double lo = range[0];
            double hi = range[1];
            final double tolerance = 1.0e-4;
            final double margin = 0.02;
            if (Math.abs(lo - tmin) <= tolerance && lo <= tmax + tolerance) {
                lo = Math.min(lo, tmin - margin);
            }
            if (Math.abs(hi - tmax) <= tolerance && hi >= tmin - tolerance) {
                hi = Math.max(hi, tmax + margin);
            }
            if (lo < hi) {
                return new double[] {lo, hi};
            }
        } catch (final RuntimeException ignored) {
            // Measurement is only an optimization; an exact-range cut may still work.
        }
        return range;
    }

    /**
     * 同草图同区间（或更长）的切割体覆盖整个材料时，精确布尔本应返回空；
     * 但刀面与材料所有侧面完全共面时 SMLib 会报 BOOLEAN_FAILED。这里在
     * 调用内核前直接判定“材料被完全切掉”，与旧后端留下的可见结果不同：
     * 旧后端因盒近似偶尔会留下不可见/半截材料（save 中见过 boxes=0 但仍渲染）。
     */
    private static boolean cutFullyCoversMaterial(final Solid material, final Solid cut) {
        if (!material.sketchId().equals(cut.sketchId())) {
            return false;
        }
        if (material.shape() instanceof final Solid.Shape.Extrusion extrusion
                && cut.shape() instanceof final Solid.Shape.Cut cutter) {
            final double[] m = extrusion.params().depthRange();
            final double[] c = cutter.params().depthRange();
            return c[0] <= m[0] + 1.0e-6 && c[1] >= m[1] - 1.0e-6;
        }
        if (material.shape() instanceof final Solid.Shape.Revolution revolution
                && cut.shape() instanceof final Solid.Shape.RevolutionCut cutter) {
            return revolution.params().equals(cutter.params());
        }
        return false;
    }

    private static boolean isBooleanRetryCode(final GeometryError.Code code) {
        return code == GeometryError.Code.BOOLEAN_FAILED
                || code == GeometryError.Code.INVALID_RESULT;
    }

    private static double volumeTolerance(final double targetVolume, final double toolVolume) {
        return Math.max(1.0e-7, (Math.abs(targetVolume) + Math.abs(toolVolume)) * 1.0e-8);
    }

    private static GeometryKernelException invalidBooleanVolume(final String detail) {
        return new GeometryKernelException(new GeometryError(
                GeometryError.Code.INVALID_RESULT, "boolean",
                "difference result volume is impossible (" + detail + ")"));
    }

    /** 差值运算的结果体积只能在 [target-tool, target] 之间。 */
    private boolean booleanVolumeValid(final double targetVolume, final double toolVolume,
                                       final BodyHandle result, final boolean allowNoop) {
        final MeasureInfo measure = kernel.measure(result);
        if (measure == null) {
            return false;
        }
        final double resultVolume = measure.volume();
        if (!Double.isFinite(resultVolume) || resultVolume < 0.0) {
            return false;
        }
        final double tolerance = volumeTolerance(targetVolume, toolVolume);
        if (resultVolume > targetVolume + tolerance) {
            return false;
        }
        if (resultVolume < targetVolume - toolVolume - tolerance) {
            return false;
        }
        return allowNoop || resultVolume < targetVolume
                - Math.max(1.0e-9, Math.abs(targetVolume) * 1.0e-9);
    }

    /**
     * 相切的旧切割刀面（例如圆弧刀具刚好擦到材料面）会让精确布尔拒绝。
     * 首次失败后用刀具体包围盒中心等比放大极小的相对量重试，足以打断相切/
     * 共面接触而不改变可见尺寸；每次结果都用体积上下界校验，避免 SMLib 在
     * 退化刀具上返回“原样不动”或异常小体积时被当成成功。
     */
    private BodyHandle booleanDifference(final BodyHandle target, final BodyHandle tool,
                                         final List<BodyHandle> owned) {
        final MeasureInfo targetMeasure = kernel.measure(target);
        final MeasureInfo toolMeasure = kernel.measure(tool);
        if (targetMeasure == null || toolMeasure == null) {
            return kernel.booleanOp(BooleanOp.DIFFERENCE, target, List.of(tool));
        }
        final double targetVolume = targetMeasure.volume();
        final double toolVolume = toolMeasure.volume();
        final double tolerance = volumeTolerance(targetVolume, toolVolume);
        GeometryKernelException last = null;
        try {
            final BodyHandle first = kernel.booleanOp(BooleanOp.DIFFERENCE, target,
                    List.of(tool));
            if (booleanVolumeValid(targetVolume, toolVolume, first, true)) {
                return first;
            }
            owned.add(first);
            last = invalidBooleanVolume("first attempt");
        } catch (final GeometryKernelException error) {
            if (error.error().code() == GeometryError.Code.EMPTY_RESULT
                    && toolVolume >= targetVolume - tolerance) {
                throw error; // genuinely removed the whole material
            }
            if (isBooleanRetryCode(error.error().code())
                    || error.error().code() == GeometryError.Code.EMPTY_RESULT) {
                last = isBooleanRetryCode(error.error().code()) ? error
                        : invalidBooleanVolume("empty result from an undersized tool");
            } else {
                throw error;
            }
        }
        final MeasureInfo measure = toolMeasure;
        if (measure.bbox() == null) {
            throw last == null ? invalidBooleanVolume("no tool bbox") : last;
        }
        final Vec3 min = measure.bbox().min();
        final Vec3 max = measure.bbox().max();
        final Vec3 center = new Vec3((min.x() + max.x()) * 0.5,
                (min.y() + max.y()) * 0.5, (min.z() + max.z()) * 0.5);
        for (final double factor : new double[] {1.0005, 1.002, 1.005}) {
            final BodyHandle expanded = kernel.transform(tool,
                    new TransformSpec.Scale(center, factor));
            owned.add(expanded);
            final double expandedVolume = toolVolume * factor * factor * factor;
            try {
                final BodyHandle result = kernel.booleanOp(BooleanOp.DIFFERENCE, target,
                        List.of(expanded));
                if (booleanVolumeValid(targetVolume, expandedVolume, result, false)) {
                    return result;
                }
                owned.add(result);
                last = invalidBooleanVolume("expanded attempt " + factor);
            } catch (final GeometryKernelException error) {
                if (error.error().code() == GeometryError.Code.EMPTY_RESULT
                        && expandedVolume >= targetVolume
                        - volumeTolerance(targetVolume, expandedVolume)) {
                    throw error;
                }
                if (isBooleanRetryCode(error.error().code())
                        || error.error().code() == GeometryError.Code.EMPTY_RESULT) {
                    last = isBooleanRetryCode(error.error().code()) ? error
                            : invalidBooleanVolume("expanded empty result");
                } else {
                    throw error;
                }
            }
        }
        throw last == null ? invalidBooleanVolume("no valid attempt") : last;
    }

    /** 旋转切割：贴轴退化轮廓优先用微移轴心的干净刀具，再走布尔容错重试。 */
    private BodyHandle booleanCut(final Solid cut, final Profile2D profile, final Frame3 frame,
                                  final BodyHandle target, final BodyHandle tool,
                                  final List<BodyHandle> owned) {
        if (cut.shape() instanceof final Solid.Shape.RevolutionCut revolved
                && profileTouchesAxis(profile, revolved.params())) {
            final BodyHandle shifted = shiftedRevolutionTool(profile, frame, revolved.params());
            if (shifted != null) {
                owned.add(shifted);
                try {
                    return booleanDifference(target, shifted, owned);
                } catch (final GeometryKernelException error) {
                    if (!isBooleanRetryCode(error.error().code())) {
                        throw error;
                    }
                }
            }
        }
        try {
            return booleanDifference(target, tool, owned);
        } catch (final GeometryKernelException error) {
            if (!(cut.shape() instanceof final Solid.Shape.RevolutionCut revolved)
                    || !isBooleanRetryCode(error.error().code())) {
                throw error;
            }
            final BodyHandle shifted = shiftedRevolutionTool(profile, frame, revolved.params());
            if (shifted == null) {
                throw error;
            }
            owned.add(shifted);
            return booleanDifference(target, shifted, owned);
        }
    }

    private static boolean profileTouchesAxis(final Profile2D profile,
                                              final Revolve.Params params) {
        final double dirLength = Math.hypot(params.dirU(), params.dirV());
        if (!(dirLength > 1.0e-12)) {
            return false;
        }
        final double perpU = -params.dirV() / dirLength;
        final double perpV = params.dirU() / dirLength;
        final List<double[]> points = new ArrayList<>();
        for (final Region2D region : profile.regions()) {
            sampleCurves(region.outer(), points);
            for (final List<Curve2D> hole : region.holes()) {
                sampleCurves(hole, points);
            }
        }
        double minDistance = Double.MAX_VALUE;
        double maxRadius = 0.0;
        for (final double[] point : points) {
            final double du = point[0] - params.axisU();
            final double dv = point[1] - params.axisV();
            final double distance = Math.abs(du * perpU + dv * perpV);
            minDistance = Math.min(minDistance, distance);
            maxRadius = Math.max(maxRadius, Math.hypot(du, dv));
        }
        if (points.isEmpty()) {
            return false;
        }
        return minDistance <= Math.max(1.0e-4, maxRadius * 1.0e-4);
    }

    /**
     * 旧存档里有些整圈旋转切割的轮廓刚好贴着旋转轴（甚至轮廓自身在轴上形成
     * 尖点）。SMLib 能建出 revolve 体，但随后布尔会因相切/退化而失败或悄悄
     * 不切。把旋转轴沿“远离轮廓主体”的法向挪 1e-4 左右再试：轮毂处多出
     * 极小的孔，实体不再自接触，布尔即可按真实几何切除。
     */
    @Nullable
    private BodyHandle shiftedRevolutionTool(final Profile2D profile, final Frame3 frame,
                                             final Revolve.Params params) {
        final double dirLength = Math.hypot(params.dirU(), params.dirV());
        if (!(dirLength > 1.0e-12)) {
            return null;
        }
        final double perpU = -params.dirV() / dirLength;
        final double perpV = params.dirU() / dirLength;
        double signedSum = 0.0;
        int count = 0;
        double maxRadius = 0.0;
        final List<double[]> points = new ArrayList<>();
        for (final Region2D region : profile.regions()) {
            sampleCurves(region.outer(), points);
            for (final List<Curve2D> hole : region.holes()) {
                sampleCurves(hole, points);
            }
        }
        for (final double[] point : points) {
            final double du = point[0] - params.axisU();
            final double dv = point[1] - params.axisV();
            final double signed = du * perpU + dv * perpV;
            final double radius = Math.hypot(du, dv);
            signedSum += signed;
            maxRadius = Math.max(maxRadius, radius);
            count++;
        }
        if (count == 0 || Math.abs(signedSum) < 1.0e-12) {
            return null;
        }
        final double epsilon = Math.max(1.0e-5, Math.min(1.0e-3, maxRadius * 1.0e-3));
        final double side = signedSum > 0.0 ? -1.0 : 1.0;
        final double axisU = params.axisU() + side * epsilon * perpU;
        final double axisV = params.axisV() + side * epsilon * perpV;
        return kernel.revolve(profile, frame, new RevolveSpec(new Vec2(axisU, axisV),
                new Vec2(params.dirU(), params.dirV()), params.signedRadians()));
    }

    private static void sampleCurves(final List<Curve2D> curves, final List<double[]> out) {
        for (final Curve2D curve : curves) {
            if (curve instanceof final Line2 line) {
                out.add(new double[] {line.a().x(), line.a().y()});
                out.add(new double[] {line.b().x(), line.b().y()});
            } else if (curve instanceof final Circle2 circle) {
                out.add(new double[] {circle.center().x(), circle.center().y()});
                out.add(new double[] {circle.center().x() + circle.radius(),
                        circle.center().y()});
                out.add(new double[] {circle.center().x() - circle.radius(),
                        circle.center().y()});
                out.add(new double[] {circle.center().x(),
                        circle.center().y() + circle.radius()});
                out.add(new double[] {circle.center().x(),
                        circle.center().y() - circle.radius()});
            } else if (curve instanceof final Arc2 arc) {
                final double mid = arc.startAngleRad() + arc.sweepAngleRad() * 0.5;
                out.add(new double[] {arc.center().x() + arc.radius()
                        * Math.cos(arc.startAngleRad()),
                        arc.center().y() + arc.radius() * Math.sin(arc.startAngleRad())});
                out.add(new double[] {arc.center().x() + arc.radius() * Math.cos(mid),
                        arc.center().y() + arc.radius() * Math.sin(mid)});
                out.add(new double[] {arc.center().x() + arc.radius()
                        * Math.cos(arc.startAngleRad() + arc.sweepAngleRad()),
                        arc.center().y() + arc.radius()
                                * Math.sin(arc.startAngleRad() + arc.sweepAngleRad())});
            } else if (curve instanceof final Bezier2 bezier) {
                out.add(new double[] {bezier.p0().x(), bezier.p0().y()});
                out.add(new double[] {bezier.c1().x(), bezier.c1().y()});
                out.add(new double[] {bezier.c2().x(), bezier.c2().y()});
                out.add(new double[] {bezier.p3().x(), bezier.p3().y()});
            }
        }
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
                                    @Nullable final Vector3d planeOrigin,
                                    @Nullable final Vector3d planeNormal) {
        final BakeResult baked = kernel.bake(handle,
                new BakeSpec(TessellationSpec.render(), true, true, null));
        if (!baked.ok() || baked.mesh() == null || baked.topology() == null) {
            return null;
        }
        final SolidMesh.Mesh mesh = GeometryOutputAdapter.toMesh(
                baked.mesh(), baked.topology(), planeOrigin, planeNormal);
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

    private record CopyStep(TransformSpec transform, @Nullable Vec3 offset) {
    }

    private static EdgeSelector selectorOf(final Solid.Shape.EdgeRef ref) {
        final List<Vec3> polyline = new ArrayList<>();
        for (final double[] p : ref.curvePoints()) {
            polyline.add(new Vec3(p[0], p[1], p[2]));
        }
        return new EdgeSelector(
                new Vec3(ref.ax(), ref.ay(), ref.az()),
                new Vec3(ref.bx(), ref.by(), ref.bz()),
                polyline,
                new Vec3(ref.n1x(), ref.n1y(), ref.n1z()),
                new Vec3(ref.n2x(), ref.n2y(), ref.n2z()),
                ref.isCurve() ? EdgeSelector.Role.TANGENT_CHAIN
                        : EdgeSelector.Role.ONE_EDGE);
    }

    private static Solid.Shape.EdgeRef translateRef(final Solid.Shape.EdgeRef ref,
                                                    final Vec3 offset) {
        final double[] curve = ref.curve();
        final double[] shifted = new double[curve.length];
        for (int i = 0; i + 2 < curve.length; i += 3) {
            shifted[i] = curve[i] + offset.x();
            shifted[i + 1] = curve[i + 1] + offset.y();
            shifted[i + 2] = curve[i + 2] + offset.z();
        }
        return new Solid.Shape.EdgeRef(ref.solidId(),
                ref.ax() + offset.x(), ref.ay() + offset.y(), ref.az() + offset.z(),
                ref.bx() + offset.x(), ref.by() + offset.y(), ref.bz() + offset.z(),
                ref.n1x(), ref.n1y(), ref.n1z(), ref.n2x(), ref.n2y(), ref.n2z(),
                shifted);
    }

    /**
     * Mirror/Pattern 源列表里的 Fillet 特征：只收集归属该源材料的棱；镜像时把棱反射到
     * 镜像空间，阵列时保持基坐标（由 evaluateCopies 按副本偏移平移）。
     */
    private static List<FilletJob> sourceFilletJobs(final List<UUID> sourceIds,
                                                    final Solid material,
                                                    final Map<UUID, Solid> byId,
                                                    @Nullable final Vec3 mirrorPoint,
                                                    @Nullable final Vec3 mirrorNormal) {
        final List<FilletJob> out = new ArrayList<>();
        for (final UUID sourceId : sourceIds) {
            final Solid source = byId.get(sourceId);
            if (!(source.shape() instanceof final Solid.Shape.Fillet fillet)) {
                continue;
            }
            final List<Solid.Shape.EdgeRef> refs = new ArrayList<>();
            for (final Solid.Shape.EdgeRef ref : fillet.edges()) {
                if (!material.id().equals(ref.solidId())) {
                    continue;
                }
                refs.add(mirrorPoint != null && mirrorNormal != null
                        ? reflectRef(ref, mirrorPoint, mirrorNormal) : ref);
            }
            if (!refs.isEmpty()) {
                out.add(new FilletJob(fillet.radius(), List.copyOf(refs)));
            }
        }
        return out;
    }

    private static Solid.Shape.EdgeRef reflectRef(final Solid.Shape.EdgeRef ref,
                                                  final Vec3 point, final Vec3 normal) {
        double nx = normal.x();
        double ny = normal.y();
        double nz = normal.z();
        final double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len > 1.0e-12) {
            nx /= len;
            ny /= len;
            nz /= len;
        }
        final double[] a = reflectPoint(ref.ax(), ref.ay(), ref.az(), point, nx, ny, nz);
        final double[] b = reflectPoint(ref.bx(), ref.by(), ref.bz(), point, nx, ny, nz);
        final double[] n1 = reflectDirection(ref.n1x(), ref.n1y(), ref.n1z(), nx, ny, nz);
        final double[] n2 = reflectDirection(ref.n2x(), ref.n2y(), ref.n2z(), nx, ny, nz);
        final double[] curve = ref.curve();
        final double[] reflected = new double[curve.length];
        for (int i = 0; i + 2 < curve.length; i += 3) {
            final double[] p = reflectPoint(curve[i], curve[i + 1], curve[i + 2],
                    point, nx, ny, nz);
            reflected[i] = p[0];
            reflected[i + 1] = p[1];
            reflected[i + 2] = p[2];
        }
        return new Solid.Shape.EdgeRef(ref.solidId(),
                a[0], a[1], a[2], b[0], b[1], b[2],
                n1[0], n1[1], n1[2], n2[0], n2[1], n2[2], reflected);
    }

    private static double[] reflectPoint(final double x, final double y, final double z,
                                         final Vec3 point, final double nx, final double ny,
                                         final double nz) {
        final double dx = x - point.x();
        final double dy = y - point.y();
        final double dz = z - point.z();
        final double d = dx * nx + dy * ny + dz * nz;
        return new double[] {x - 2.0 * d * nx, y - 2.0 * d * ny, z - 2.0 * d * nz};
    }

    private static double[] reflectDirection(final double x, final double y, final double z,
                                             final double nx, final double ny, final double nz) {
        final double d = x * nx + y * ny + z * nz;
        return new double[] {x - 2.0 * d * nx, y - 2.0 * d * ny, z - 2.0 * d * nz};
    }

    private boolean remapFilletJobs(final List<Solid> fillets, final List<Solid> materials,
                                    final Map<UUID, Solid> byId,
                                    final Collection<Sketch> sketches,
                                    final Map<UUID, List<FilletJob>> jobs,
                                    final Map<UUID, List<FilletJob>> featureJobs) {
        final Map<UUID, double[]> bounds = new LinkedHashMap<>();
        for (final Solid fillet : fillets) {
            final Solid.Shape.Fillet f = (Solid.Shape.Fillet) fillet.shape();
            if (f.edges().isEmpty()) {
                continue;
            }
            final Map<UUID, List<Solid.Shape.EdgeRef>> byMaterial = new LinkedHashMap<>();
            final Map<UUID, List<Solid.Shape.EdgeRef>> byFeature = new LinkedHashMap<>();
            for (final Solid.Shape.EdgeRef ref : f.edges()) {
                final Solid src = byId.get(ref.solidId());
                if (src != null && (src.shape() instanceof Solid.Shape.Mirror
                        || src.shape() instanceof Solid.Shape.Pattern)) {
                    // 旧后端把指向镜像/阵列特征的棱在产物生成时应用
                    byFeature.computeIfAbsent(src.id(), ignored -> new ArrayList<>()).add(ref);
                    continue;
                }
                if (src != null && src.shape() instanceof Solid.Shape.Clone) {
                    // 旧后端不会把圆角作用到 Clone 产物上（clone 只复制选中的
                    // 材料/切割/圆角特征）；这里同样跳过，不触发整体回退。
                    continue;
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
            for (final Map.Entry<UUID, List<Solid.Shape.EdgeRef>> entry : byFeature.entrySet()) {
                featureJobs.computeIfAbsent(entry.getKey(), ignored -> new ArrayList<>())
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
    private Optional<Solid.Placed> evaluateMaterial(final Solid material, final List<Solid> cuts,
                                                    final List<FilletJob> fillets,
                                                    final Collection<Sketch> sketches) {
        final Sketch materialSketch = material.resolve(sketches);
        if (materialSketch == null) {
            // Legacy saves can contain a material whose sketch was deleted.
            // Such a material produces no geometry; skip it instead of
            // dragging the whole body through the legacy backend.
            return Optional.empty();
        }
        final Frame3 frame = frameOf(materialSketch.plane());
        if (frame == null) {
            return Optional.empty();
        }
        final Profile2D materialProfile = SketchProfiles.findExactProfile(materialSketch);
        if (materialProfile.isEmpty()) {
            return Optional.empty();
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
                if (cutFullyCoversMaterial(material, cut)) {
                    return Optional.empty();
                }
                final Sketch cutSketch = cut.resolve(sketches);
                if (cutSketch == null) {
                    continue; // 旧后端对缺草图的切割也是跳过
                }
                final Frame3 cutFrame = frameOf(cutSketch.plane());
                if (cutFrame == null) {
                    continue;
                }
                final Profile2D cutProfile = SketchProfiles.findExactProfile(cutSketch);
                if (cutProfile.isEmpty()) {
                    continue;
                }
                final BodyHandle tool = createCutTool(cut, cutProfile, cutFrame, handle);
                if (tool == null) {
                    return null;
                }
                owned.add(tool);
                try {
                    final BodyHandle next = booleanCut(cut, cutProfile, cutFrame, handle, tool,
                            owned);
                    owned.add(next);
                    handle = next;
                } catch (final GeometryKernelException error) {
                    if (error.error().code() == GeometryError.Code.EMPTY_RESULT) {
                        // The cutter removed the whole material (for example a
                        // small feature fully covered by a later pocket).
                        // Legacy evaluation simply drops that material; it is
                        // not an unsupported feature and must not trigger a
                        // whole-body legacy fallback.
                        return Optional.empty();
                    }
                    throw error;
                }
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

            final Vector3d planeNormal = materialSketch.plane() == null
                    ? null : materialSketch.plane().normal();
            final Vector3d planeOrigin = materialSketch.plane() == null
                    ? null : materialSketch.plane().origin();
            final Solid.Placed placed = bakePlaced(material, handle, planeOrigin, planeNormal);
            return placed == null ? null : Optional.of(placed);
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
        try {
            kernel.close();
        } finally {
            restartNeeded = false;
        }
    }
}
