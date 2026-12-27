package com.ovo.sablestopnow.part;

import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4d;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 新装配体内部配合的纯逻辑求解器（§6.3 / §6.5）。
 *
 * <p>全部在 body plot 局部系计算：实例变换只包含平移 + 旋转 + 固定镜像因子，
 * 不触碰 Sable 物理。采用迭代投影（以当前位姿为 warm start），每次“应用”
 * 同步求到收敛；拖动时把鼠标给出的候选位姿交给同一求解器投影到约束流形。
 *
 * <p>冲突/过约束时返回 {@code converged=false} 与具体配合项，且**不应用任何
 * 修改**（返回输入位姿），不会产生 NaN 或把实例甩飞。
 */
public final class AssemblyMateSolver {

    private static final int MAX_ITERATIONS = 64;
    private static final double CONVERGE_EPS = 1.0e-5;
    private static final double CONFLICT_EPS = 1.0e-4;

    private AssemblyMateSolver() {
    }

    public enum Status {
        ACTIVE,
        DISABLED,
        INVALID,
        SUPPRESSED,
        DANGLING,
    }

    public record Conflict(UUID mateId, double residual, String reason) {
    }

    public record SolveResult(Map<UUID, InstanceTransform> transforms,
                              boolean converged,
                              List<Conflict> conflicts,
                              int iterations) {
        public SolveResult {
            transforms = Map.copyOf(transforms);
            conflicts = List.copyOf(conflicts);
        }

        public InstanceTransform transformOf(final UUID instanceId,
                                             final InstanceTransform fallback) {
            return transforms.getOrDefault(instanceId, fallback);
        }
    }

    // ============ 类型过滤 / 状态 ============

    /** 该配合类型允许选择哪些几何元素。 */
    public static boolean kindAllowed(final AssemblyMateKind kind, final MateGeomKind geomKind) {
        if (kind == null || geomKind == null) {
            return false;
        }
        return switch (kind) {
            case COINCIDENT, DISTANCE -> geomKind == MateGeomKind.POINT
                    || geomKind == MateGeomKind.LINE || geomKind == MateGeomKind.PLANE;
            case ANGLE -> geomKind == MateGeomKind.LINE || geomKind == MateGeomKind.PLANE;
            case CONCENTRIC -> geomKind == MateGeomKind.CIRCLE
                    || geomKind == MateGeomKind.CYLINDER_AXIS;
            case TANGENT -> geomKind == MateGeomKind.CIRCLE
                    || geomKind == MateGeomKind.CYLINDER_AXIS
                    || geomKind == MateGeomKind.LINE || geomKind == MateGeomKind.PLANE;
        };
    }

    /** 两端组合是否受支持（§6 的点/线/面距离、重合、角度、同心、相切）。 */
    public static boolean compatible(final AssemblyMateKind kind, final MateGeomKind a,
                                     final MateGeomKind b) {
        if (!kindAllowed(kind, a) || !kindAllowed(kind, b)) {
            return false;
        }
        return switch (kind) {
            case COINCIDENT, DISTANCE -> (a == MateGeomKind.POINT && (b == MateGeomKind.POINT
                    || b == MateGeomKind.LINE || b == MateGeomKind.PLANE))
                    || (b == MateGeomKind.POINT && (a == MateGeomKind.LINE
                    || a == MateGeomKind.PLANE))
                    || (a == MateGeomKind.LINE && (b == MateGeomKind.LINE
                    || b == MateGeomKind.PLANE))
                    || (b == MateGeomKind.LINE && a == MateGeomKind.PLANE)
                    || (a == MateGeomKind.PLANE && b == MateGeomKind.PLANE);
            case ANGLE -> (a == MateGeomKind.LINE || a == MateGeomKind.PLANE)
                    && (b == MateGeomKind.LINE || b == MateGeomKind.PLANE);
            case CONCENTRIC -> a.circular() && b.circular();
            case TANGENT -> (a.circular() || b.circular())
                    && tangentSupported(a, b);
        };
    }

    private static boolean tangentSupported(final MateGeomKind a, final MateGeomKind b) {
        return switch (a) {
            case CIRCLE -> b == MateGeomKind.CIRCLE || b == MateGeomKind.CYLINDER_AXIS
                    || b == MateGeomKind.LINE || b == MateGeomKind.PLANE;
            case CYLINDER_AXIS -> b == MateGeomKind.CIRCLE || b == MateGeomKind.CYLINDER_AXIS
                    || b == MateGeomKind.LINE || b == MateGeomKind.PLANE;
            case LINE, PLANE -> b.circular();
            case POINT -> false;
        };
    }

    public static Status status(final AssemblyMate mate,
                                final Map<UUID, PartInstance> instances) {
        if (mate == null) {
            return Status.INVALID;
        }
        if (!mate.enabled()) {
            return Status.DISABLED;
        }
        if (!mate.valid()) {
            return Status.INVALID;
        }
        final MateEndpoint a = mate.a();
        final MateEndpoint b = mate.b();
        if (!a.isPart() && !b.isPart()) {
            return Status.INVALID;
        }
        for (final MateEndpoint endpoint : new MateEndpoint[] {a, b}) {
            if (endpoint.isBody()) {
                if (!endpoint.body().bodyId().equals(mate.bodyId())) {
                    return Status.INVALID;
                }
                continue;
            }
            final PartGeomRef ref = endpoint.part();
            if (!ref.valid()) {
                return Status.INVALID;
            }
            final PartInstance inst = instances == null ? null : instances.get(ref.instanceId());
            if (inst == null || !inst.bodyId().equals(mate.bodyId())
                    || !inst.partId().equals(ref.partId())) {
                return Status.DANGLING;
            }
            if (inst.driver() != null || !inst.mateEnabled()) {
                return Status.SUPPRESSED;
            }
        }
        if (a.isPart() && b.isPart()
                && a.part().instanceId().equals(b.part().instanceId())) {
            return Status.INVALID;
        }
        if (!compatible(mate.kind(), a.geom().kind(), b.geom().kind())) {
            return Status.INVALID;
        }
        return Status.ACTIVE;
    }

    public static Status status(final AssemblyMate mate, final Collection<PartInstance> instances) {
        return status(mate, index(instances));
    }

    // ============ 求解 ============

    public static SolveResult solveBody(final UUID bodyId, final Collection<PartInstance> instances,
                                        final Collection<AssemblyMate> mates) {
        final Map<UUID, PartInstance> byId = index(instances);
        final Map<UUID, InstanceTransform> initial = new LinkedHashMap<>();
        for (final PartInstance inst : byId.values()) {
            if (bodyId == null || inst.bodyId().equals(bodyId)) {
                initial.put(inst.id(), inst.transform());
            }
        }
        return solveFrom(bodyId, byId, mates, initial);
    }

    /**
     * 拖动投影：先采用候选位姿作为被拖实例的初始值，再运行同一套约束求解。
     *
     * <p>被拖实例若是某条配合的活动端，约束会把它拉回流形（受限方向锁死）；
     * 若它只是其它实例的锚点，则被驱动的实例会跟随更新。自由实例只保留候选位姿。
     */
    public static SolveResult projectDrag(final UUID bodyId, final Collection<PartInstance> instances,
                                          final Collection<AssemblyMate> mates,
                                          final UUID draggedId, final InstanceTransform proposed) {
        final Map<UUID, PartInstance> byId = index(instances);
        final Map<UUID, InstanceTransform> initial = new LinkedHashMap<>();
        for (final PartInstance inst : byId.values()) {
            if (bodyId == null || inst.bodyId().equals(bodyId)) {
                initial.put(inst.id(), inst.transform());
            }
        }
        if (draggedId != null && proposed != null && initial.containsKey(draggedId)) {
            initial.put(draggedId, proposed);
        }
        return solveFrom(bodyId, byId, mates, initial);
    }

    private static SolveResult solveFrom(final UUID bodyId,
                                         final Map<UUID, PartInstance> byId,
                                         final Collection<AssemblyMate> mates,
                                         final Map<UUID, InstanceTransform> initial) {
        final Map<UUID, InstanceTransform> original = new LinkedHashMap<>(initial);
        if (bodyId == null || mates == null || mates.isEmpty()) {
            return new SolveResult(original, true, List.of(), 0);
        }
        final List<AssemblyMate> active = new ArrayList<>();
        for (final AssemblyMate mate : mates) {
            if (mate == null || !mate.bodyId().equals(bodyId)) {
                continue;
            }
            if (status(mate, byId) != Status.ACTIVE) {
                continue;
            }
            final Pair pair = normalizedPair(mate);
            if (pair == null) {
                continue;
            }
            if (pair.anchor.isPart()
                    && !byId.containsKey(pair.anchor.part().instanceId())) {
                continue;
            }
            if (pair.movable.isPart()
                    && !byId.containsKey(pair.movable.part().instanceId())) {
                continue;
            }
            active.add(mate);
        }
        if (active.isEmpty()) {
            return new SolveResult(original, true, List.of(), 0);
        }
        // 对每个 part-part 配合选择“活动端”：优先移动约束更少的一侧。约束分数由
        // 与实例相连的其它配合数量构成，已连到机身的实例再给高权重。这样已有相切/
        // 机身配合的零件也能被移动（只要它比另一侧自由度更多），而完全被锁死的一侧
        // 不会被硬拉导致冲突。
        final List<OrientedMate> base = new ArrayList<>();
        for (final AssemblyMate mate : active) {
            final Pair pair = normalizedPair(mate);
            if (pair == null) {
                continue;
            }
            boolean swap = false;
            if (pair.anchor.isPart() && pair.movable.isPart()) {
                final Map<UUID, Integer> scores = constraintScores(active, mate.id());
                final int scoreA = scores.getOrDefault(pair.anchor.part().instanceId(), 0);
                final int scoreB = scores.getOrDefault(pair.movable.part().instanceId(), 0);
                swap = scoreB > scoreA;
            }
            base.add(swap
                    ? new OrientedMate(mate, pair.movable, pair.anchor, true)
                    : new OrientedMate(mate, pair.anchor, pair.movable, false));
        }
        SolveResult first = solveOriented(byId, active, base, original);
        if (first.converged()) {
            return first;
        }
        // 双方约束分数相同而启发式选错时，逐个翻转 part-part 配合的活动端再试。
        for (int i = 0; i < base.size(); i++) {
            final OrientedMate om = base.get(i);
            if (!om.mate().a().isPart() || !om.mate().b().isPart()) {
                continue;
            }
            final List<OrientedMate> alt = new ArrayList<>(base);
            alt.set(i, new OrientedMate(om.mate(), om.movable(), om.anchor(), !om.swapped()));
            final SolveResult retry = solveOriented(byId, active, alt, original);
            if (retry.converged()) {
                return retry;
            }
        }
        // 最后再试一次：把所有 part-part 配合的活动端整体反向。
        final List<OrientedMate> allFlipped = new ArrayList<>(base.size());
        boolean anyPair = false;
        for (final OrientedMate om : base) {
            if (om.mate().a().isPart() && om.mate().b().isPart()) {
                anyPair = true;
                allFlipped.add(new OrientedMate(om.mate(), om.movable(), om.anchor(),
                        !om.swapped()));
            } else {
                allFlipped.add(om);
            }
        }
        if (anyPair) {
            final SolveResult retry = solveOriented(byId, active, allFlipped, original);
            if (retry.converged()) {
                return retry;
            }
        }
        return first;
    }

    /** 按指定活动端方向执行迭代投影求解。 */
    private static SolveResult solveOriented(final Map<UUID, PartInstance> byId,
                                              final List<AssemblyMate> active,
                                              final List<OrientedMate> oriented,
                                              final Map<UUID, InstanceTransform> original) {
        final Map<UUID, InstanceTransform> current = new LinkedHashMap<>(original);
        boolean converged = false;
        int iterations = 0;
        double worst = Double.POSITIVE_INFINITY;
        List<Conflict> conflicts = List.of();
        for (int iter = 1; iter <= MAX_ITERATIONS; iter++) {
            iterations = iter;
            for (final OrientedMate om : oriented) {
                final AssemblyMate mate = om.mate();
                final MateEndpoint fixedEp = om.anchor();
                final MateEndpoint movingEp = om.movable();
                if (!movingEp.isPart()) {
                    continue;
                }
                final UUID moveId = movingEp.part().instanceId();
                final MateGeom fixedGeom = endpointGeom(fixedEp, byId, current);
                final MateGeom movingGeom = endpointGeom(movingEp, byId, current);
                final InstanceTransform mt = current.get(moveId);
                if (fixedGeom == null || movingGeom == null || mt == null) {
                    continue;
                }
                final InstanceTransform next;
                if (!om.swapped()) {
                    next = projectPair(mate.kind(), fixedGeom, movingGeom,
                            mt, mate.value(), mate.flip());
                } else if (mate.kind() == AssemblyMateKind.DISTANCE
                        && fixedGeom.kind() == MateGeomKind.PLANE
                        && movingGeom.kind() == MateGeomKind.PLANE) {
                    // 面-面距离的“参考侧”由锚点法线决定，交换活动端时不能简单把 flip 反转；
                    // 这里按原约束等价式求移动锚点平面的投影（见方法注释）。
                    next = projectPlanePlaneDistanceMovingAnchor(movingGeom, fixedGeom,
                            mt, mate.value(), mate.flip());
                } else {
                    next = projectPair(mate.kind(), fixedGeom, movingGeom,
                            mt, mate.value(), mate.flip());
                }
                if (next != null && finite(next)) {
                    current.put(moveId, next);
                }
            }
            worst = 0.0;
            conflicts = new ArrayList<>();
            for (final AssemblyMate mate : active) {
                final double residual = residual(mate, byId, current);
                if (!Double.isFinite(residual)) {
                    worst = Double.POSITIVE_INFINITY;
                    conflicts.add(new Conflict(mate.id(), Double.POSITIVE_INFINITY,
                            "non-finite residual"));
                    continue;
                }
                worst = Math.max(worst, residual);
                if (residual > CONFLICT_EPS) {
                    conflicts.add(new Conflict(mate.id(), residual, "residual too large"));
                }
            }
            if (worst <= CONVERGE_EPS) {
                converged = true;
                break;
            }
        }
        if (!converged) {
            // 冲突/过约束：不应用任何修改，保留调用前的位姿，避免甩飞。
            if (conflicts.isEmpty()) {
                conflicts = new ArrayList<>();
                final double residual = worst;
                for (final AssemblyMate mate : active) {
                    conflicts.add(new Conflict(mate.id(), residual, "over-constrained"));
                }
            }
            return new SolveResult(original, false, conflicts, iterations);
        }
        for (final Map.Entry<UUID, InstanceTransform> entry : current.entrySet()) {
            if (!finite(entry.getValue())) {
                return new SolveResult(original, false,
                        List.of(new Conflict(null, Double.POSITIVE_INFINITY,
                                "non-finite transform")), iterations);
            }
        }
        return new SolveResult(current, true, List.of(), iterations);
    }

    /** 某实例在其它配合里的“约束分数”（相连配合数 + 已接地权重 50）。 */
    private static Map<UUID, Integer> constraintScores(final List<AssemblyMate> active,
                                                       final UUID excludedMateId) {
        final Map<UUID, Integer> scores = new HashMap<>();
        for (final AssemblyMate mate : active) {
            if (excludedMateId != null && excludedMateId.equals(mate.id())) {
                continue;
            }
            if (mate.a().isPart()) {
                scores.merge(mate.a().part().instanceId(), 1, Integer::sum);
            }
            if (mate.b().isPart()) {
                scores.merge(mate.b().part().instanceId(), 1, Integer::sum);
            }
        }
        for (final UUID id : groundedParts(active, excludedMateId)) {
            scores.merge(id, 50, Integer::sum);
        }
        return scores;
    }

    /** 单条配合的残差（距离单位 + 角度/方向无量纲误差合并；用于诊断/测试）。 */
    public static double residual(final AssemblyMate mate, final Map<UUID, PartInstance> byId,
                                  final Map<UUID, InstanceTransform> transforms) {
        final Pair pair = normalizedPair(mate);
        if (pair == null) {
            return Double.POSITIVE_INFINITY;
        }
        final MateGeom a = endpointGeom(pair.anchor, byId, transforms);
        final MateGeom b = endpointGeom(pair.movable, byId, transforms);
        if (a == null || b == null) {
            return Double.POSITIVE_INFINITY;
        }
        final double r = switch (mate.kind()) {
            case COINCIDENT -> residualCoincident(a, b, mate.flip());
            case DISTANCE -> residualDistance(a, b, mate.value(), mate.flip());
            case ANGLE -> residualAngle(a, b, mate.value());
            case CONCENTRIC -> residualConcentric(a, b, mate.flip());
            case TANGENT -> residualTangent(a, b, mate.flip());
        };
        return Double.isFinite(r) ? r : Double.POSITIVE_INFINITY;
    }

    // ============ 约束投影 ============

    @Nullable
    private static InstanceTransform projectPair(final AssemblyMateKind kind, final MateGeom anchor,
                                                 final MateGeom movable, final InstanceTransform t,
                                                 final double value, final boolean flip) {
        try {
            return switch (kind) {
                case COINCIDENT -> projectCoincident(anchor, movable, t, flip);
                case DISTANCE -> projectDistance(anchor, movable, t, value, flip);
                case ANGLE -> projectAngle(anchor, movable, t, value, flip);
                case CONCENTRIC -> projectConcentric(anchor, movable, t, flip);
                case TANGENT -> projectTangent(anchor, movable, t, flip);
            };
        } catch (final RuntimeException ignored) {
            return null;
        }
    }

    @Nullable
    private static InstanceTransform projectCoincident(final MateGeom a, final MateGeom b,
                                                       final InstanceTransform t, final boolean flip) {
        final MateGeomKind ka = a.kind();
        final MateGeomKind kb = b.kind();
        if (ka == MateGeomKind.POINT && kb == MateGeomKind.POINT) {
            return translate(t, new Vector3d(a.origin()).sub(b.origin()));
        }
        if ((ka == MateGeomKind.POINT && kb == MateGeomKind.LINE)
                || (ka == MateGeomKind.LINE && kb == MateGeomKind.POINT)) {
            if (kb == MateGeomKind.POINT) {
                final Vector3d target = closestOnLine(b.origin(), a.origin(), a.direction());
                return translate(t, target.sub(b.origin()));
            }
            final Vector3d closest = closestOnLine(a.origin(), b.origin(), b.direction());
            return translate(t, new Vector3d(a.origin()).sub(closest));
        }
        if ((ka == MateGeomKind.POINT && kb == MateGeomKind.PLANE)
                || (ka == MateGeomKind.PLANE && kb == MateGeomKind.POINT)) {
            if (kb == MateGeomKind.POINT) {
                final double s = a.direction().dot(new Vector3d(b.origin()).sub(a.origin()));
                return translate(t, a.direction().mul(-s));
            }
            final double s = b.direction().dot(new Vector3d(a.origin()).sub(b.origin()));
            return translate(t, b.direction().mul(s));
        }
        if (ka == MateGeomKind.LINE && kb == MateGeomKind.LINE) {
            final Vector3d target = b.direction().dot(a.direction()) >= 0.0
                    ? a.direction() : a.direction().negate();
            final InstanceTransform nt = aimDirection(t, b.direction(), target, b.origin());
            final Vector3d closest = closestOnLine(b.origin(), a.origin(), a.direction());
            return translate(nt, closest.sub(b.origin()));
        }
        if (ka == MateGeomKind.PLANE && kb == MateGeomKind.PLANE) {
            final Vector3d target = flip ? a.direction().negate() : a.direction();
            final InstanceTransform nt = aimDirection(t, b.direction(), target, b.origin());
            final double s = a.direction().dot(new Vector3d(b.origin()).sub(a.origin()));
            return translate(nt, a.direction().mul(-s));
        }
        if ((ka == MateGeomKind.LINE && kb == MateGeomKind.PLANE)
                || (ka == MateGeomKind.PLANE && kb == MateGeomKind.LINE)) {
            if (ka == MateGeomKind.LINE) {
                // 活动端是平面：平面应包含锚定直线。
                final Vector3d lineDir = a.direction();
                Vector3d n = new Vector3d(b.direction());
                n.fma(-n.dot(lineDir), lineDir);
                if (n.lengthSquared() < 1.0e-12) {
                    n = a.perpendicular();
                }
                n.normalize();
                if (n.dot(b.direction()) < 0.0) {
                    n.negate();
                }
                final InstanceTransform nt = aimDirection(t, b.direction(), n, b.origin());
                final double s = n.dot(new Vector3d(a.origin()).sub(b.origin()));
                return translate(nt, n.mul(s));
            }
            // 活动端是直线：直线落在锚定平面内。
            final Vector3d lineDir = b.direction();
            Vector3d dir = new Vector3d(lineDir);
            dir.fma(-dir.dot(a.direction()), a.direction());
            if (dir.lengthSquared() < 1.0e-12) {
                dir = a.perpendicular();
            }
            dir.normalize();
            if (dir.dot(lineDir) < 0.0) {
                dir.negate();
            }
            final InstanceTransform nt = aimDirection(t, lineDir, dir, b.origin());
            final double s = a.direction().dot(new Vector3d(b.origin()).sub(a.origin()));
            return translate(nt, a.direction().mul(-s));
        }
        return t;
    }

    @Nullable
    private static InstanceTransform projectDistance(final MateGeom a, final MateGeom b,
                                                      final InstanceTransform t, final double value,
                                                      final boolean flip) {
        // R6-9：允许负数。面/线-面类配合用有符号值（符号表达在法线哪一侧），
        // 点-点/线类无向距离取绝对值（负号与反转一样用于换侧）。
        final double absValue = Math.abs(value);
        final boolean negateSide = flip ^ (value < 0.0);
        final MateGeomKind ka = a.kind();
        final MateGeomKind kb = b.kind();
        if (ka == MateGeomKind.POINT && kb == MateGeomKind.POINT) {
            Vector3d d = new Vector3d(b.origin()).sub(a.origin());
            final double len = d.length();
            if (len < 1.0e-9) {
                d.set(1, 0, 0);
            } else {
                d.div(len);
            }
            final Vector3d target = new Vector3d(a.origin()).fma(absValue, d);
            return translate(t, target.sub(b.origin()));
        }
        if ((ka == MateGeomKind.POINT && kb == MateGeomKind.LINE)
                || (ka == MateGeomKind.LINE && kb == MateGeomKind.POINT)) {
            if (kb == MateGeomKind.POINT) {
                final Vector3d closest = closestOnLine(b.origin(), a.origin(), a.direction());
                Vector3d perp = new Vector3d(b.origin()).sub(closest);
                final double len = perp.length();
                if (len < 1.0e-9) {
                    perp = a.perpendicular();
                } else {
                    perp.div(len);
                }
                if (negateSide) {
                    perp.negate();
                }
                final Vector3d target = new Vector3d(closest).fma(absValue, perp);
                return translate(t, target.sub(b.origin()));
            }
            final Vector3d closest = closestOnLine(a.origin(), b.origin(), b.direction());
            Vector3d perp = new Vector3d(closest).sub(a.origin());
            final double len = perp.length();
            if (len < 1.0e-9) {
                perp = b.perpendicular();
            } else {
                perp.div(len);
            }
            if (negateSide) {
                perp.negate();
            }
            final Vector3d targetClosest = new Vector3d(a.origin()).fma(absValue, perp);
            return translate(t, targetClosest.sub(closest));
        }
        if ((ka == MateGeomKind.POINT && kb == MateGeomKind.PLANE)
                || (ka == MateGeomKind.PLANE && kb == MateGeomKind.POINT)) {
            final double targetSigned = flip ? -value : value;
            if (kb == MateGeomKind.POINT) {
                final double s = a.direction().dot(new Vector3d(b.origin()).sub(a.origin()));
                return translate(t, a.direction().mul(targetSigned - s));
            }
            final double s = b.direction().dot(new Vector3d(a.origin()).sub(b.origin()));
            return translate(t, b.direction().mul(s - targetSigned));
        }
        if (ka == MateGeomKind.LINE && kb == MateGeomKind.LINE) {
            final Vector3d targetDir = b.direction().dot(a.direction()) >= 0.0
                    ? a.direction() : a.direction().negate();
            final InstanceTransform nt = aimDirection(t, b.direction(), targetDir, b.origin());
            final Vector3d closest = closestOnLine(b.origin(), a.origin(), a.direction());
            Vector3d perp = new Vector3d(b.origin()).sub(closest);
            final double len = perp.length();
            if (len < 1.0e-9) {
                perp = a.perpendicular();
            } else {
                perp.div(len);
            }
            if (negateSide) {
                perp.negate();
            }
            final Vector3d targetOrigin = new Vector3d(closest).fma(absValue, perp);
            return translate(nt, targetOrigin.sub(b.origin()));
        }
        if (ka == MateGeomKind.PLANE && kb == MateGeomKind.PLANE) {
            final Vector3d targetNormal = flip ? a.direction().negate() : a.direction();
            final InstanceTransform nt = aimDirection(t, b.direction(), targetNormal, b.origin());
            final double s = a.direction().dot(new Vector3d(b.origin()).sub(a.origin()));
            final double targetSigned = flip ? -value : value;
            return translate(nt, a.direction().mul(targetSigned - s));
        }
        if ((ka == MateGeomKind.LINE && kb == MateGeomKind.PLANE)
                || (ka == MateGeomKind.PLANE && kb == MateGeomKind.LINE)) {
            final double targetSigned = flip ? -value : value;
            if (ka == MateGeomKind.LINE) {
                final Vector3d lineDir = a.direction();
                Vector3d n = new Vector3d(b.direction());
                n.fma(-n.dot(lineDir), lineDir);
                if (n.lengthSquared() < 1.0e-12) {
                    n = a.perpendicular();
                }
                n.normalize();
                if (n.dot(b.direction()) < 0.0) {
                    n.negate();
                }
                final InstanceTransform nt = aimDirection(t, b.direction(), n, b.origin());
                final double s = n.dot(new Vector3d(a.origin()).sub(b.origin()));
                return translate(nt, n.mul(s - targetSigned));
            }
            final Vector3d lineDir = b.direction();
            Vector3d dir = new Vector3d(lineDir);
            dir.fma(-dir.dot(a.direction()), a.direction());
            if (dir.lengthSquared() < 1.0e-12) {
                dir = a.perpendicular();
            }
            dir.normalize();
            if (dir.dot(lineDir) < 0.0) {
                dir.negate();
            }
            final InstanceTransform nt = aimDirection(t, lineDir, dir, b.origin());
            final double s = a.direction().dot(new Vector3d(b.origin()).sub(a.origin()));
            return translate(nt, a.direction().mul(targetSigned - s));
        }
        return t;
    }

    /**
     * 面-面距离配合在“移动原 anchor(A)、固定原 movable(B)”时保持原约束语义的投影。
     *
     * <p>原约束（anchor=A, movable=B，sN=flip?-1:1）：
     * {@code B.n = sN * A.n} 且 {@code A.n · (B.o - A.o) = sN * d}；
     * 等价于 {@code A.n = sN * B.n} 且 {@code B.n · (A.o - B.o) = -d}。
     * 因此移动 A 时目标法线仍由 sN 决定，而平移目标恒为 {@code -d}（不再随 flip 变号）。
     */
    @Nullable
    private static InstanceTransform projectPlanePlaneDistanceMovingAnchor(
            final MateGeom anchorA, final MateGeom movableB,
            final InstanceTransform t, final double value, final boolean flip) {
        final double targetValue = value;
        final double sN = flip ? -1.0 : 1.0;
        final Vector3d bDir = movableB.direction();
        final Vector3d targetNormal = new Vector3d(bDir).mul(sN);
        final InstanceTransform nt = aimDirection(t, anchorA.direction(), targetNormal,
                anchorA.origin());
        final double signed = bDir.dot(new Vector3d(anchorA.origin()).sub(movableB.origin()));
        final double targetSigned = -targetValue;
        return translate(nt, bDir.mul(targetSigned - signed));
    }

    @Nullable
    private static InstanceTransform projectAngle(final MateGeom a, final MateGeom b,
                                                  final InstanceTransform t, final double value,
                                                  final boolean flip) {
        // R6-9：保留符号——负角向反方向旋转（与反转叠加）。
        final double angleDeg = Math.max(-180.0, Math.min(180.0, value));
        final double theta = Math.toRadians(angleDeg);
        final MateGeomKind ka = a.kind();
        final MateGeomKind kb = b.kind();
        if ((ka == MateGeomKind.LINE && kb == MateGeomKind.LINE)
                || (ka == MateGeomKind.PLANE && kb == MateGeomKind.PLANE)) {
            final Vector3d dA = a.direction();
            final Vector3d dB = b.direction();
            Vector3d axis = new Vector3d(dA).cross(dB);
            if (axis.lengthSquared() < 1.0e-12) {
                axis = a.perpendicular();
            } else {
                axis.normalize();
            }
            if (flip) {
                axis.negate();
            }
            final Vector3d target = rotate(dA, axis, theta);
            return aimDirection(t, dB, target, b.origin());
        }
        if (ka == MateGeomKind.LINE && kb == MateGeomKind.PLANE) {
            // 角度 = 直线与平面的夹角；法线与直线夹角 = 90° - angle。
            final double phi = Math.toRadians(90.0 - angleDeg);
            final Vector3d lineDir = a.direction();
            final Vector3d normal = b.direction();
            Vector3d axis = new Vector3d(lineDir).cross(normal);
            if (axis.lengthSquared() < 1.0e-12) {
                axis = a.perpendicular();
            } else {
                axis.normalize();
            }
            if (flip) {
                axis.negate();
            }
            final Vector3d targetNormal = rotate(lineDir, axis, phi);
            return aimDirection(t, normal, targetNormal, b.origin());
        }
        if (ka == MateGeomKind.PLANE && kb == MateGeomKind.LINE) {
            final double phi = Math.toRadians(90.0 - angleDeg);
            final Vector3d normal = a.direction();
            final Vector3d lineDir = b.direction();
            Vector3d axis = new Vector3d(normal).cross(lineDir);
            if (axis.lengthSquared() < 1.0e-12) {
                axis = a.perpendicular();
            } else {
                axis.normalize();
            }
            if (flip) {
                axis.negate();
            }
            final Vector3d targetLine = rotate(normal, axis, phi);
            return aimDirection(t, lineDir, targetLine, b.origin());
        }
        return t;
    }

    @Nullable
    private static InstanceTransform projectConcentric(final MateGeom a, final MateGeom b,
                                                        final InstanceTransform t,
                                                        final boolean flip) {
        final Vector3d targetDir = flip ? a.direction().negate() : a.direction();
        final InstanceTransform nt = aimDirection(t, b.direction(), targetDir, b.origin());
        final Vector3d offset = new Vector3d(b.origin()).sub(a.origin());
        final Vector3d perp = new Vector3d(offset).fma(-offset.dot(a.direction()), a.direction());
        return translate(nt, perp.negate());
    }

    // ============ 相切 ============

    /**
     * 相切约束投影。支持圆/圆柱面/线/面中至少一端为圆或圆柱的组合：
     * 圆-圆（外切/内切由 flip 切换）、圆-线、圆-面、圆-圆柱、圆柱-圆柱、圆柱-线、圆柱-面。
     * 与其它配合一样在 body plot 局部系里解算，旋转作用于活动端自身原点、再平移贴合。
     */
    @Nullable
    private static InstanceTransform projectTangent(final MateGeom a, final MateGeom b,
                                                    final InstanceTransform t, final boolean flip) {
        final MateGeomKind ka = a.kind();
        final MateGeomKind kb = b.kind();
        if (ka == MateGeomKind.CIRCLE && kb == MateGeomKind.CIRCLE) {
            final Vector3d target = nearestParallelDirection(b.direction(), a.direction());
            final InstanceTransform nt = aimDirection(t, b.direction(), target, b.origin());
            final Vector3d cA = a.origin();
            final Vector3d cB = b.origin();
            final Vector3d normal = a.direction();
            final Vector3d perp = perpendicularComponent(new Vector3d(cB).sub(cA), normal);
            final Vector3d side = safeNormalize(perp, a.perpendicular());
            final double targetDistance = flip
                    ? Math.abs(a.radius() - b.radius()) : a.radius() + b.radius();
            final Vector3d targetCenter = new Vector3d(cA).fma(targetDistance, side);
            return translate(nt, targetCenter.sub(cB));
        }
        if (ka == MateGeomKind.CIRCLE && kb == MateGeomKind.LINE) {
            final Vector3d normal = a.direction();
            final Vector3d lineDir = b.direction();
            Vector3d targetDir = perpendicularComponent(lineDir, normal);
            targetDir = safeNormalize(targetDir, a.perpendicular());
            if (targetDir.dot(lineDir) < 0.0) {
                targetDir.negate();
            }
            final InstanceTransform nt = aimDirection(t, lineDir, targetDir, b.origin());
            final Vector3d center = a.origin();
            final Vector3d closest = closestOnLine(center, b.origin(), targetDir);
            final Vector3d radial = new Vector3d(center).sub(closest);
            final Vector3d radialIn = perpendicularComponent(radial, normal);
            Vector3d side = safeNormalize(radialIn, new Vector3d(normal).cross(targetDir));
            if (side.lengthSquared() < 1.0e-12) {
                side = a.perpendicular();
            }
            if (flip) {
                side.negate();
            }
            final Vector3d desiredClosest = new Vector3d(center).fma(-a.radius(), side);
            return translate(nt, desiredClosest.sub(closest));
        }
        if (ka == MateGeomKind.LINE && kb == MateGeomKind.CIRCLE) {
            final Vector3d lineDir = a.direction();
            final Vector3d normal = b.direction();
            Vector3d targetNormal = perpendicularComponent(normal, lineDir);
            targetNormal = safeNormalize(targetNormal, a.perpendicular());
            if (targetNormal.dot(normal) < 0.0) {
                targetNormal.negate();
            }
            final InstanceTransform nt = aimDirection(t, normal, targetNormal, b.origin());
            final Vector3d center = b.origin();
            final Vector3d closest = closestOnLine(center, a.origin(), lineDir);
            final Vector3d radial = new Vector3d(center).sub(closest);
            final Vector3d radialIn = perpendicularComponent(radial, targetNormal);
            Vector3d dir = safeNormalize(radialIn, new Vector3d(targetNormal).cross(lineDir));
            if (dir.lengthSquared() < 1.0e-12) {
                dir = targetNormal.cross(a.perpendicular()).normalize();
            }
            if (dir.dot(radial) < 0.0) {
                dir.negate();
            }
            if (flip) {
                dir.negate();
            }
            final Vector3d desiredRadial = dir.mul(b.radius());
            return translate(nt, desiredRadial.sub(radial));
        }
        if (ka == MateGeomKind.PLANE && kb == MateGeomKind.CIRCLE) {
            final Vector3d planeNormal = a.direction();
            final Vector3d circleNormal = b.direction();
            Vector3d targetNormal = perpendicularComponent(circleNormal, planeNormal);
            targetNormal = safeNormalize(targetNormal, a.perpendicular());
            if (targetNormal.dot(circleNormal) < 0.0) {
                targetNormal.negate();
            }
            final InstanceTransform nt = aimDirection(t, circleNormal, targetNormal, b.origin());
            final Vector3d center = b.origin();
            final double signed = planeNormal.dot(new Vector3d(center).sub(a.origin()));
            int sign = signed < 0.0 ? -1 : 1;
            if (flip) {
                sign = -sign;
            }
            final double targetSigned = sign * b.radius();
            return translate(nt, planeNormal.mul(targetSigned - signed));
        }
        if (ka == MateGeomKind.CIRCLE && kb == MateGeomKind.PLANE) {
            final Vector3d circleNormal = a.direction();
            final Vector3d planeNormal = b.direction();
            Vector3d targetNormal = perpendicularComponent(planeNormal, circleNormal);
            targetNormal = safeNormalize(targetNormal, a.perpendicular());
            if (targetNormal.dot(planeNormal) < 0.0) {
                targetNormal.negate();
            }
            final InstanceTransform nt = aimDirection(t, planeNormal, targetNormal, b.origin());
            final Vector3d nP = targetNormal;
            final Vector3d center = a.origin();
            final double signed = nP.dot(new Vector3d(center).sub(b.origin()));
            int sign = signed < 0.0 ? -1 : 1;
            if (flip) {
                sign = -sign;
            }
            final double targetSigned = sign * a.radius();
            return translate(nt, nP.mul(signed - targetSigned));
        }
        if (ka == MateGeomKind.CYLINDER_AXIS && kb == MateGeomKind.CIRCLE) {
            final Vector3d axis = a.direction();
            final Vector3d targetNormal = nearestParallelDirection(b.direction(), axis);
            final InstanceTransform nt = aimDirection(t, b.direction(), targetNormal, b.origin());
            final Vector3d center = b.origin();
            final Vector3d off = new Vector3d(center).sub(a.origin());
            final Vector3d perp = perpendicularComponent(off, axis);
            final Vector3d dir = safeNormalize(perp, a.perpendicular());
            final double targetDistance = flip
                    ? Math.abs(a.radius() - b.radius()) : a.radius() + b.radius();
            final Vector3d target = new Vector3d(a.origin())
                    .fma(targetDistance, dir).fma(off.dot(axis), axis);
            return translate(nt, target.sub(center));
        }
        if (ka == MateGeomKind.CIRCLE && kb == MateGeomKind.CYLINDER_AXIS) {
            final Vector3d circleNormal = a.direction();
            final Vector3d targetAxis = nearestParallelDirection(b.direction(), circleNormal);
            final InstanceTransform nt = aimDirection(t, b.direction(), targetAxis, b.origin());
            final Vector3d axis = targetAxis;
            final Vector3d off = new Vector3d(a.origin()).sub(b.origin());
            final Vector3d perp = perpendicularComponent(off, axis);
            final Vector3d dir = safeNormalize(perp, a.perpendicular());
            final double targetDistance = flip
                    ? Math.abs(a.radius() - b.radius()) : a.radius() + b.radius();
            return translate(nt, perp.sub(dir.mul(targetDistance)));
        }
        if (ka == MateGeomKind.CYLINDER_AXIS && kb == MateGeomKind.CYLINDER_AXIS) {
            final Vector3d axis = a.direction();
            final Vector3d targetAxis = nearestParallelDirection(b.direction(), axis);
            final InstanceTransform nt = aimDirection(t, b.direction(), targetAxis, b.origin());
            final Vector3d off = new Vector3d(b.origin()).sub(a.origin());
            final Vector3d perp = perpendicularComponent(off, targetAxis);
            final Vector3d dir = safeNormalize(perp, a.perpendicular());
            final double targetDistance = flip
                    ? Math.abs(a.radius() - b.radius()) : a.radius() + b.radius();
            return translate(nt, dir.mul(targetDistance).sub(perp));
        }
        if (ka == MateGeomKind.PLANE && kb == MateGeomKind.CYLINDER_AXIS) {
            final Vector3d planeNormal = a.direction();
            final Vector3d axis = b.direction();
            Vector3d targetAxis = perpendicularComponent(axis, planeNormal);
            targetAxis = safeNormalize(targetAxis, a.perpendicular());
            if (targetAxis.dot(axis) < 0.0) {
                targetAxis.negate();
            }
            final InstanceTransform nt = aimDirection(t, axis, targetAxis, b.origin());
            final double signed = planeNormal.dot(new Vector3d(b.origin()).sub(a.origin()));
            int sign = signed < 0.0 ? -1 : 1;
            if (flip) {
                sign = -sign;
            }
            final double targetSigned = sign * b.radius();
            return translate(nt, planeNormal.mul(targetSigned - signed));
        }
        if (ka == MateGeomKind.CYLINDER_AXIS && kb == MateGeomKind.PLANE) {
            final Vector3d axis = a.direction();
            final Vector3d planeNormal = b.direction();
            Vector3d targetNormal = perpendicularComponent(planeNormal, axis);
            targetNormal = safeNormalize(targetNormal, a.perpendicular());
            if (targetNormal.dot(planeNormal) < 0.0) {
                targetNormal.negate();
            }
            final InstanceTransform nt = aimDirection(t, planeNormal, targetNormal, b.origin());
            final Vector3d nP = targetNormal;
            final double signed = nP.dot(new Vector3d(a.origin()).sub(b.origin()));
            int sign = signed < 0.0 ? -1 : 1;
            if (flip) {
                sign = -sign;
            }
            final double targetSigned = sign * a.radius();
            return translate(nt, nP.mul(signed - targetSigned));
        }
        if (ka == MateGeomKind.CYLINDER_AXIS && kb == MateGeomKind.LINE) {
            final Vector3d axis = a.direction();
            final Vector3d targetDir = nearestParallelDirection(b.direction(), axis);
            final InstanceTransform nt = aimDirection(t, b.direction(), targetDir, b.origin());
            final Vector3d off = new Vector3d(b.origin()).sub(a.origin());
            final Vector3d perp = perpendicularComponent(off, axis);
            final Vector3d dir = safeNormalize(perp, a.perpendicular());
            return translate(nt, dir.mul(a.radius()).sub(perp));
        }
        if (ka == MateGeomKind.LINE && kb == MateGeomKind.CYLINDER_AXIS) {
            final Vector3d lineDir = a.direction();
            final Vector3d targetAxis = nearestParallelDirection(b.direction(), lineDir);
            final InstanceTransform nt = aimDirection(t, b.direction(), targetAxis, b.origin());
            final Vector3d off = new Vector3d(b.origin()).sub(a.origin());
            final Vector3d perp = perpendicularComponent(off, lineDir);
            final Vector3d dir = safeNormalize(perp, a.perpendicular());
            return translate(nt, dir.mul(b.radius()).sub(perp));
        }
        return t;
    }

    private static double residualTangent(final MateGeom a, final MateGeom b, final boolean flip) {
        final MateGeomKind ka = a.kind();
        final MateGeomKind kb = b.kind();
        if (ka == MateGeomKind.CIRCLE && kb == MateGeomKind.CIRCLE) {
            final Vector3d normal = a.direction();
            final Vector3d off = new Vector3d(b.origin()).sub(a.origin());
            final double normalOffset = Math.abs(off.dot(normal));
            final double radial = perpendicularComponent(off, normal).length();
            final double target = flip
                    ? Math.abs(a.radius() - b.radius()) : a.radius() + b.radius();
            return parallelAngle(normal, b.direction()) + normalOffset + Math.abs(radial - target);
        }
        if ((ka == MateGeomKind.CIRCLE && kb == MateGeomKind.LINE)
                || (ka == MateGeomKind.LINE && kb == MateGeomKind.CIRCLE)) {
            final MateGeom circle = ka == MateGeomKind.CIRCLE ? a : b;
            final MateGeom line = ka == MateGeomKind.LINE ? a : b;
            final Vector3d n = circle.direction();
            final double orientation = Math.abs(line.direction().dot(n));
            final double normalOffset = Math.abs(new Vector3d(line.origin())
                    .sub(circle.origin()).dot(n));
            final double distance = distancePointLine(circle.origin(), line.origin(),
                    line.direction());
            return orientation + normalOffset + Math.abs(distance - circle.radius());
        }
        if ((ka == MateGeomKind.CIRCLE && kb == MateGeomKind.PLANE)
                || (ka == MateGeomKind.PLANE && kb == MateGeomKind.CIRCLE)) {
            final MateGeom circle = ka == MateGeomKind.CIRCLE ? a : b;
            final MateGeom plane = ka == MateGeomKind.PLANE ? a : b;
            final double orientation = Math.abs(circle.direction().dot(plane.direction()));
            final double signed = plane.direction().dot(new Vector3d(circle.origin())
                    .sub(plane.origin()));
            return orientation + Math.abs(Math.abs(signed) - circle.radius());
        }
        if ((ka == MateGeomKind.CIRCLE && kb == MateGeomKind.CYLINDER_AXIS)
                || (ka == MateGeomKind.CYLINDER_AXIS && kb == MateGeomKind.CIRCLE)) {
            final MateGeom circle = ka == MateGeomKind.CIRCLE ? a : b;
            final MateGeom cylinder = ka == MateGeomKind.CYLINDER_AXIS ? a : b;
            final double parallel = parallelAngle(circle.direction(), cylinder.direction());
            final Vector3d off = new Vector3d(circle.origin()).sub(cylinder.origin());
            final double radial = perpendicularComponent(off, cylinder.direction()).length();
            final double target = flip
                    ? Math.abs(cylinder.radius() - circle.radius())
                    : cylinder.radius() + circle.radius();
            return parallel + Math.abs(radial - target);
        }
        if (ka == MateGeomKind.CYLINDER_AXIS && kb == MateGeomKind.CYLINDER_AXIS) {
            final double parallel = parallelAngle(a.direction(), b.direction());
            final Vector3d off = new Vector3d(b.origin()).sub(a.origin());
            final double radial = perpendicularComponent(off, a.direction()).length();
            final double target = flip
                    ? Math.abs(a.radius() - b.radius()) : a.radius() + b.radius();
            return parallel + Math.abs(radial - target);
        }
        if ((ka == MateGeomKind.CYLINDER_AXIS && kb == MateGeomKind.PLANE)
                || (ka == MateGeomKind.PLANE && kb == MateGeomKind.CYLINDER_AXIS)) {
            final MateGeom cylinder = ka == MateGeomKind.CYLINDER_AXIS ? a : b;
            final MateGeom plane = ka == MateGeomKind.PLANE ? a : b;
            final double orientation = Math.abs(cylinder.direction().dot(plane.direction()));
            final double signed = plane.direction().dot(new Vector3d(cylinder.origin())
                    .sub(plane.origin()));
            return orientation + Math.abs(Math.abs(signed) - cylinder.radius());
        }
        if ((ka == MateGeomKind.CYLINDER_AXIS && kb == MateGeomKind.LINE)
                || (ka == MateGeomKind.LINE && kb == MateGeomKind.CYLINDER_AXIS)) {
            final MateGeom cylinder = ka == MateGeomKind.CYLINDER_AXIS ? a : b;
            final MateGeom line = ka == MateGeomKind.LINE ? a : b;
            final double parallel = parallelAngle(cylinder.direction(), line.direction());
            final Vector3d off = new Vector3d(line.origin()).sub(cylinder.origin());
            final double radial = perpendicularComponent(off, cylinder.direction()).length();
            return parallel + Math.abs(radial - cylinder.radius());
        }
        return Double.POSITIVE_INFINITY;
    }

    private static Vector3d nearestParallelDirection(final Vector3d current, final Vector3d target) {
        final Vector3d out = new Vector3d(target);
        if (current != null && out.dot(current) < 0.0) {
            out.negate();
        }
        return out.normalize();
    }

    private static Vector3d safeNormalize(final Vector3d value, final Vector3d fallback) {
        if (value != null && value.lengthSquared() >= 1.0e-18) {
            return new Vector3d(value).normalize();
        }
        if (fallback != null && fallback.lengthSquared() >= 1.0e-18) {
            return new Vector3d(fallback).normalize();
        }
        return new Vector3d(1.0, 0.0, 0.0);
    }

    private static Vector3d perpendicularComponent(final Vector3d value, final Vector3d axis) {
        final Vector3d out = new Vector3d(value);
        final Vector3d unit = new Vector3d(axis).normalize();
        return out.fma(-out.dot(unit), unit);
    }

    private static double parallelAngle(final Vector3d a, final Vector3d b) {
        final double angle = angleRad(a, b);
        return Math.min(angle, Math.PI - angle);
    }

    // ============ 残差 ============

    private static double residualCoincident(final MateGeom a, final MateGeom b,
                                             final boolean flip) {
        final MateGeomKind ka = a.kind();
        final MateGeomKind kb = b.kind();
        if (ka == MateGeomKind.POINT && kb == MateGeomKind.POINT) {
            return a.origin().distance(b.origin());
        }
        if ((ka == MateGeomKind.POINT && kb == MateGeomKind.LINE)
                || (ka == MateGeomKind.LINE && kb == MateGeomKind.POINT)) {
            if (kb == MateGeomKind.POINT) {
                return distancePointLine(b.origin(), a.origin(), a.direction());
            }
            return distancePointLine(a.origin(), b.origin(), b.direction());
        }
        if ((ka == MateGeomKind.POINT && kb == MateGeomKind.PLANE)
                || (ka == MateGeomKind.PLANE && kb == MateGeomKind.POINT)) {
            if (kb == MateGeomKind.POINT) {
                return Math.abs(a.direction().dot(new Vector3d(b.origin()).sub(a.origin())));
            }
            return Math.abs(b.direction().dot(new Vector3d(a.origin()).sub(b.origin())));
        }
        if (ka == MateGeomKind.LINE && kb == MateGeomKind.LINE) {
            final double parallel = Math.min(angleRad(a.direction(), b.direction()),
                    angleRad(a.direction(), b.direction().negate()));
            return parallel + distancePointLine(b.origin(), a.origin(), a.direction());
        }
        if (ka == MateGeomKind.PLANE && kb == MateGeomKind.PLANE) {
            final Vector3d target = flip ? a.direction().negate() : a.direction();
            return angleRad(target, b.direction())
                    + Math.abs(a.direction().dot(new Vector3d(b.origin()).sub(a.origin())));
        }
        if ((ka == MateGeomKind.LINE && kb == MateGeomKind.PLANE)
                || (ka == MateGeomKind.PLANE && kb == MateGeomKind.LINE)) {
            final MateGeom line = ka == MateGeomKind.LINE ? a : b;
            final MateGeom plane = ka == MateGeomKind.PLANE ? a : b;
            return Math.abs(line.direction().dot(plane.direction()))
                    + Math.abs(plane.direction().dot(new Vector3d(line.origin()).sub(plane.origin())));
        }
        return Double.POSITIVE_INFINITY;
    }

    private static double residualDistance(final MateGeom a, final MateGeom b,
                                           final double value, final boolean flip) {
        final double target = Math.abs(value);
        final MateGeomKind ka = a.kind();
        final MateGeomKind kb = b.kind();
        if (ka == MateGeomKind.POINT && kb == MateGeomKind.POINT) {
            return Math.abs(a.origin().distance(b.origin()) - target);
        }
        if ((ka == MateGeomKind.POINT && kb == MateGeomKind.LINE)
                || (ka == MateGeomKind.LINE && kb == MateGeomKind.POINT)) {
            final double d = kb == MateGeomKind.POINT
                    ? distancePointLine(b.origin(), a.origin(), a.direction())
                    : distancePointLine(a.origin(), b.origin(), b.direction());
            return Math.abs(d - target);
        }
        if ((ka == MateGeomKind.POINT && kb == MateGeomKind.PLANE)
                || (ka == MateGeomKind.PLANE && kb == MateGeomKind.POINT)) {
            final double targetSigned = flip ? -value : value;
            final double s = kb == MateGeomKind.POINT
                    ? a.direction().dot(new Vector3d(b.origin()).sub(a.origin()))
                    : b.direction().dot(new Vector3d(a.origin()).sub(b.origin()));
            return Math.abs(s - targetSigned);
        }
        if (ka == MateGeomKind.LINE && kb == MateGeomKind.LINE) {
            final double parallel = Math.min(angleRad(a.direction(), b.direction()),
                    angleRad(a.direction(), b.direction().negate()));
            final double d = distancePointLine(b.origin(), a.origin(), a.direction());
            return parallel + Math.abs(d - target);
        }
        if (ka == MateGeomKind.PLANE && kb == MateGeomKind.PLANE) {
            final Vector3d targetNormal = flip ? a.direction().negate() : a.direction();
            final double s = a.direction().dot(new Vector3d(b.origin()).sub(a.origin()));
            final double targetSigned = flip ? -value : value;
            return angleRad(targetNormal, b.direction()) + Math.abs(s - targetSigned);
        }
        if ((ka == MateGeomKind.LINE && kb == MateGeomKind.PLANE)
                || (ka == MateGeomKind.PLANE && kb == MateGeomKind.LINE)) {
            final MateGeom line = ka == MateGeomKind.LINE ? a : b;
            final MateGeom plane = ka == MateGeomKind.PLANE ? a : b;
            final double orientation = Math.abs(line.direction().dot(plane.direction()));
            final double s = plane.direction().dot(new Vector3d(line.origin()).sub(plane.origin()));
            final double targetSigned = flip ? -value : value;
            return orientation + Math.abs(s - targetSigned);
        }
        return Double.POSITIVE_INFINITY;
    }

    private static double residualAngle(final MateGeom a, final MateGeom b, final double value) {
        final double target = Math.toRadians(Math.min(180.0, Math.abs(value)));
        final MateGeomKind ka = a.kind();
        final MateGeomKind kb = b.kind();
        if ((ka == MateGeomKind.LINE && kb == MateGeomKind.LINE)
                || (ka == MateGeomKind.PLANE && kb == MateGeomKind.PLANE)) {
            return Math.abs(angleRad(a.direction(), b.direction()) - target);
        }
        if ((ka == MateGeomKind.LINE && kb == MateGeomKind.PLANE)
                || (ka == MateGeomKind.PLANE && kb == MateGeomKind.LINE)) {
            final MateGeom line = ka == MateGeomKind.LINE ? a : b;
            final MateGeom plane = ka == MateGeomKind.PLANE ? a : b;
            final double dot = Math.max(-1.0, Math.min(1.0,
                    Math.abs(line.direction().dot(plane.direction()))));
            return Math.abs(Math.asin(dot) - target);
        }
        return Double.POSITIVE_INFINITY;
    }

    private static double residualConcentric(final MateGeom a, final MateGeom b,
                                             final boolean flip) {
        final Vector3d target = flip ? a.direction().negate() : a.direction();
        final double orient = angleRad(target, b.direction());
        final Vector3d offset = new Vector3d(b.origin()).sub(a.origin());
        final Vector3d perp = new Vector3d(offset).fma(-offset.dot(a.direction()), a.direction());
        return orient + perp.length();
    }

    // ============ 端点归一化 / 几何换算 ============

    private record Pair(MateEndpoint anchor, MateEndpoint movable) {
    }

    /** 求解时实际固定端 / 活动端；swapped=true 表示活动端是原 mate 的 anchor(A)。 */
    private record OrientedMate(AssemblyMate mate, MateEndpoint anchor, MateEndpoint movable,
                                boolean swapped) {
    }

    /** 通过其它配合连通到结构面（body 端点）的零件集合（用于决定 part-part 配合移动哪一侧）。 */
    private static Set<UUID> groundedParts(final List<AssemblyMate> active,
                                           final UUID excludedMateId) {
        final Set<UUID> grounded = new LinkedHashSet<>();
        for (final AssemblyMate mate : active) {
            if (excludedMateId != null && excludedMateId.equals(mate.id())) {
                continue;
            }
            final MateEndpoint a = mate.a();
            final MateEndpoint b = mate.b();
            if (a.isBody() && b.isPart()) {
                grounded.add(b.part().instanceId());
            } else if (b.isBody() && a.isPart()) {
                grounded.add(a.part().instanceId());
            }
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (final AssemblyMate mate : active) {
                if (excludedMateId != null && excludedMateId.equals(mate.id())) {
                    continue;
                }
                if (!mate.a().isPart() || !mate.b().isPart()) {
                    continue;
                }
                final UUID aId = mate.a().part().instanceId();
                final UUID bId = mate.b().part().instanceId();
                if (grounded.contains(aId) && grounded.add(bId)) {
                    changed = true;
                }
                if (grounded.contains(bId) && grounded.add(aId)) {
                    changed = true;
                }
            }
        }
        return grounded;
    }

    /**
     * 两端角色约定：实例-实例时 A 为锚、B 为活动端；实例-结构面时结构面为锚、
     * 零件实例为活动端（无论用户先选哪一端）。
     */
    @Nullable
    private static Pair normalizedPair(final AssemblyMate mate) {
        if (mate == null) {
            return null;
        }
        final MateEndpoint a = mate.a();
        final MateEndpoint b = mate.b();
        if (a.isPart() && b.isPart()) {
            if (a.part().instanceId().equals(b.part().instanceId())) {
                return null;
            }
            return new Pair(a, b);
        }
        if (a.isPart()) {
            return new Pair(b, a);
        }
        if (b.isPart()) {
            return new Pair(a, b);
        }
        return null;
    }

    @Nullable
    private static MateGeom endpointGeom(final MateEndpoint endpoint,
                                         final Map<UUID, PartInstance> byId,
                                         final Map<UUID, InstanceTransform> transforms) {
        if (endpoint == null) {
            return null;
        }
        if (endpoint.isBody()) {
            return endpoint.body().geom();
        }
        final PartGeomRef ref = endpoint.part();
        final PartInstance inst = byId.get(ref.instanceId());
        if (inst == null) {
            return null;
        }
        final InstanceTransform tr = transforms.getOrDefault(inst.id(), inst.transform());
        return ref.geom().apply(tr);
    }

    // ============ 变换/向量工具 ============

    private static Map<UUID, PartInstance> index(final Collection<PartInstance> instances) {
        final Map<UUID, PartInstance> out = new LinkedHashMap<>();
        if (instances != null) {
            for (final PartInstance inst : instances) {
                if (inst != null) {
                    out.put(inst.id(), inst);
                }
            }
        }
        return out;
    }

    private static boolean finite(final InstanceTransform t) {
        return t != null && Double.isFinite(t.x()) && Double.isFinite(t.y()) && Double.isFinite(t.z())
                && Double.isFinite(t.qx()) && Double.isFinite(t.qy())
                && Double.isFinite(t.qz()) && Double.isFinite(t.qw());
    }

    private static InstanceTransform translate(final InstanceTransform t, final Vector3d delta) {
        return new InstanceTransform(t.x() + delta.x, t.y() + delta.y, t.z() + delta.z,
                t.qx(), t.qy(), t.qz(), t.qw(), t.mirrored());
    }

    private static InstanceTransform aimDirection(final InstanceTransform t,
                                                  final Vector3d current,
                                                  final Vector3d target,
                                                  final Vector3d pivot) {
        final Vector3d cur = new Vector3d(current);
        final Vector3d tar = new Vector3d(target);
        if (cur.lengthSquared() < 1.0e-18 || tar.lengthSquared() < 1.0e-18) {
            return t;
        }
        cur.normalize();
        tar.normalize();
        final double dot = Math.max(-1.0, Math.min(1.0, cur.dot(tar)));
        if (dot > 1.0 - 1.0e-12) {
            return t;
        }
        Vector3d axis = new Vector3d(cur).cross(tar);
        final double angle;
        if (axis.lengthSquared() < 1.0e-16) {
            axis = perpendicular(cur);
            angle = Math.PI;
        } else {
            axis.normalize();
            angle = Math.acos(dot);
        }
        final Quaterniond delta = new Quaterniond().rotationAxis(angle, axis.x, axis.y, axis.z);
        return rotateAround(t, pivot, delta);
    }

    private static InstanceTransform rotateAround(final InstanceTransform t, final Vector3d pivot,
                                                  final Quaterniond delta) {
        final Matrix4d m = new Matrix4d();
        m.translation(pivot.x, pivot.y, pivot.z);
        m.rotate(delta);
        m.translate(-pivot.x, -pivot.y, -pivot.z);
        m.mul(t.matrix());
        return InstanceTransform.fromMatrix(m);
    }

    private static Vector3d rotate(final Vector3d v, final Vector3d axis, final double angle) {
        final Vector3d a = new Vector3d(axis).normalize();
        final Quaterniond q = new Quaterniond().rotationAxis(angle, a.x, a.y, a.z);
        return q.transform(new Vector3d(v));
    }

    private static Vector3d perpendicular(final Vector3d v) {
        final Vector3d ref = Math.abs(v.y) > 0.9 ? new Vector3d(1, 0, 0)
                : new Vector3d(0, 1, 0);
        final Vector3d out = new Vector3d(ref).cross(v);
        if (out.lengthSquared() < 1.0e-18) {
            out.set(v).cross(new Vector3d(1, 0, 0));
        }
        return out.normalize();
    }

    private static Vector3d closestOnLine(final Vector3d point, final Vector3d lineOrigin,
                                          final Vector3d lineDir) {
        final Vector3d d = new Vector3d(point).sub(lineOrigin);
        return new Vector3d(lineOrigin).fma(d.dot(lineDir), lineDir);
    }

    private static double distancePointLine(final Vector3d point, final Vector3d lineOrigin,
                                            final Vector3d lineDir) {
        return point.distance(closestOnLine(point, lineOrigin, lineDir));
    }

    private static double angleRad(final Vector3d a, final Vector3d b) {
        final double dot = Math.max(-1.0, Math.min(1.0, new Vector3d(a).normalize()
                .dot(new Vector3d(b).normalize())));
        return Math.acos(dot);
    }
}
